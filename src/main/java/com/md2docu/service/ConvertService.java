package com.md2docu.service;

import com.applauncher.client.StopGuard;
import com.md2docu.model.ConvertOptions;
import com.md2docu.model.ConvertResult;
import com.md2docu.model.ConvertWarning;
import com.md2docu.util.ZipExtractor;
import com.md2docu.util.ImageResolver.LocalImagePaths;
import com.md2docu.util.PinnedRemoteFetch;
import org.jsoup.Jsoup;
import org.jsoup.safety.Safelist;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.file.Files;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import java.nio.file.Path;

import static com.md2docu.util.MarkdownText.escapeText;

@Service
public class ConvertService implements StopGuard {

    private static final long MAX_DOWNLOAD_BYTES = 10L * 1024 * 1024;
    private static final Duration DOWNLOAD_TIMEOUT = Duration.ofSeconds(15);

    private final MarkdownService markdownService;
    private final PdfConverter pdfConverter;
    private final DocxConverter docxConverter;
    private final DocxToMarkdownConverter docxToMarkdownConverter;
    private final ZipExtractor zipExtractor;
    private final RemoteDownloader remoteDownloader;
    private final ConversionResultStore resultStore;
    private final AtomicInteger activeConversions = new AtomicInteger();
    private final Semaphore conversionSlots;

    @Autowired
    public ConvertService(MarkdownService markdownService, PdfConverter pdfConverter,
                          DocxConverter docxConverter, DocxToMarkdownConverter docxToMarkdownConverter,
                          ZipExtractor zipExtractor, ConversionResultStore resultStore,
                          @org.springframework.beans.factory.annotation.Value("${app.convert.max-concurrent:2}") int maxConcurrent) {
        this(markdownService, pdfConverter, docxConverter, docxToMarkdownConverter,
            zipExtractor, resultStore, ConvertService::downloadPinned, maxConcurrent);
    }

    ConvertService(MarkdownService markdownService, PdfConverter pdfConverter,
                   DocxConverter docxConverter, DocxToMarkdownConverter docxToMarkdownConverter,
                   ZipExtractor zipExtractor, ConversionResultStore resultStore) {
        this(markdownService, pdfConverter, docxConverter, docxToMarkdownConverter,
            zipExtractor, resultStore, ConvertService::downloadPinned, 2);
    }

    ConvertService(MarkdownService markdownService, PdfConverter pdfConverter,
                   DocxConverter docxConverter, DocxToMarkdownConverter docxToMarkdownConverter,
                   ZipExtractor zipExtractor, ConversionResultStore resultStore, HttpClient httpClient) {
        this(markdownService, pdfConverter, docxConverter, docxToMarkdownConverter,
            zipExtractor, resultStore, new HttpClientDownloader(httpClient), 2);
    }

    ConvertService(MarkdownService markdownService, PdfConverter pdfConverter,
                   DocxConverter docxConverter, DocxToMarkdownConverter docxToMarkdownConverter,
                   ZipExtractor zipExtractor, ConversionResultStore resultStore, HttpClient httpClient,
                   int maxConcurrent) {
        this(markdownService, pdfConverter, docxConverter, docxToMarkdownConverter,
            zipExtractor, resultStore, new HttpClientDownloader(httpClient), maxConcurrent);
    }

    private ConvertService(MarkdownService markdownService, PdfConverter pdfConverter,
                           DocxConverter docxConverter, DocxToMarkdownConverter docxToMarkdownConverter,
                           ZipExtractor zipExtractor, ConversionResultStore resultStore, RemoteDownloader remoteDownloader,
                           int maxConcurrent) {
        if (maxConcurrent <= 0) throw new IllegalArgumentException("app.convert.max-concurrent must be positive");
        this.markdownService = markdownService;
        this.pdfConverter = pdfConverter;
        this.docxConverter = docxConverter;
        this.docxToMarkdownConverter = docxToMarkdownConverter;
        this.zipExtractor = zipExtractor;
        this.remoteDownloader = remoteDownloader;
        this.resultStore = resultStore;
        this.conversionSlots = new Semaphore(maxConcurrent);
    }

    // ── 파일 업로드 변환 ──────────────────────────────────────────────────────

    public ConvertResult convertFile(MultipartFile file, String format, ConvertOptions options) throws IOException {
        return trackConversion(() -> doConvertFile(file, format, options));
    }

    private ConvertResult doConvertFile(MultipartFile file, String format, ConvertOptions options) throws IOException {
        String name = uploadName(file, ".md", ".zip");
        byte[] bytes = file.getBytes();

        if (name.toLowerCase(Locale.ROOT).endsWith(".zip")) {
            return convertZip(bytes, format, options);
        }
        String markdown = decodeMarkdown(bytes);
        return convertMarkdown(markdown, format, options, null, baseName(name));
    }

    // ── 텍스트 직접 변환 ──────────────────────────────────────────────────────

    public ConvertResult convertText(String markdown, String format, ConvertOptions options) throws IOException {
        return trackConversion(() -> convertMarkdown(markdown, format, options, null, "document"));
    }

    // ── DOCX → Markdown 변환 ─────────────────────────────────────────────────

    public ConvertResult convertDocxToMd(MultipartFile file, boolean splitByChapter) throws IOException {
        return trackConversion(() -> doConvertDocxToMd(file, splitByChapter));
    }

    private ConvertResult doConvertDocxToMd(MultipartFile file, boolean splitByChapter) throws IOException {
        String name = uploadName(file, ".docx");
        List<ConvertWarning> warnings = new ArrayList<>();
        DocxToMarkdownConverter.Output output = docxToMarkdownConverter.convert(file.getBytes(), warnings);

        String base = baseName(name).trim()
                          .replaceAll("[/\\\\:*?\"<>|]", "")
                          .replaceAll("\\s+", "_");
        if (base.isEmpty()) base = "document";
        ConvertResult result = new ConvertResult();
        result.setJobId(UUID.randomUUID().toString());
        result.setWarnings(warnings);
        result.setDownloadUrl("/api/download/" + result.getJobId());

        if (splitByChapter) {
            Map<String, byte[]> entries = buildChapterEntries(output, base);
            result.setFileBytes(createZip(entries));
            result.setFileName(base + ".zip");
            result.setContentType("application/zip");
        } else if (output.images().isEmpty()) {
            result.setFileBytes(output.markdown().getBytes(StandardCharsets.UTF_8));
            result.setFileName(base + ".md");
            result.setContentType("text/markdown; charset=UTF-8");
        } else {
            Map<String, byte[]> entries = new LinkedHashMap<>();
            entries.put(base + ".md", output.markdown().getBytes(StandardCharsets.UTF_8));
            entries.putAll(output.images());
            result.setFileBytes(createZip(entries));
            result.setFileName(base + ".zip");
            result.setContentType("application/zip");
        }
        return resultStore.put(result);
    }

    // ── URL 변환 ──────────────────────────────────────────────────────────────

    public ConvertResult convertUrl(String url, String format, ConvertOptions options) throws IOException {
        return trackConversion(() -> doConvertUrl(url, format, options));
    }

    private ConvertResult doConvertUrl(String url, String format, ConvertOptions options) throws IOException {
        url = url == null ? "" : url.trim();
        PinnedRemoteFetch.Target target = validateUrl(url);
        String rawUrl = resolveRawUrl(url);
        if (!rawUrl.equals(url)) target = validateUrl(rawUrl);
        String path      = URI.create(rawUrl).getPath();
        String lowerPath = path.toLowerCase(Locale.ROOT);
        if (!lowerPath.endsWith(".md") && !lowerPath.endsWith(".zip")) {
            throw new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE,
                "지원하지 않는 파일 형식입니다. .md 또는 .zip URL만 허용합니다.");
        }
        byte[] content = downloadFromUrl(target);
        requireNotHtml(content);
        String fname = path.substring(Math.max(path.lastIndexOf('/') + 1, 0));
        String base  = fname.isEmpty() ? "document" : baseName(fname);
        if (lowerPath.endsWith(".zip")) {
            return convertZip(content, format, options);
        }
        String markdown = decodeMarkdown(content);
        return convertMarkdown(markdown, format, options, null, base, rawUrl);
    }

    @Override
    public Optional<String> busyReason() {
        return activeConversions.get() > 0 ? Optional.of("문서 변환 중") : Optional.empty();
    }

    private ConvertResult trackConversion(Conversion conversion) throws IOException {
        if (!conversionSlots.tryAcquire()) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                "현재 변환 작업이 많습니다. 잠시 후 다시 시도해 주세요.");
        }
        activeConversions.incrementAndGet();
        try {
            return conversion.run();
        } finally {
            activeConversions.decrementAndGet();
            conversionSlots.release();
        }
    }

    @FunctionalInterface
    private interface Conversion {
        ConvertResult run() throws IOException;
    }

    private String resolveRawUrl(String url) {
        // GitHub: .../blob/{ref}/{path} → raw.githubusercontent.com
        if (url.startsWith("https://github.com/") && url.contains("/blob/")) {
            return url.replace("https://github.com/", "https://raw.githubusercontent.com/")
                      .replaceFirst("/blob/", "/");
        }
        // GitLab: .../-/blob/{ref}/{path} → .../-/raw/{ref}/{path}
        if (url.startsWith("https://gitlab.com/") && url.contains("/-/blob/")) {
            return url.replaceFirst("/-/blob/", "/-/raw/");
        }
        return url;
    }

    private String resolveRelativeImgSrc(String html, String baseUrl) {
        URI base;
        try { base = URI.create(baseUrl); } catch (IllegalArgumentException e) { return html; }
        org.jsoup.nodes.Document doc = Jsoup.parseBodyFragment(html);
        for (org.jsoup.nodes.Element img : doc.select("img[src]")) {
            String src = img.attr("src");
            if (!src.startsWith("http://") && !src.startsWith("https://") && !src.startsWith("data:")) {
                try { img.attr("src", base.resolve(src).toString()); } catch (IllegalArgumentException ignored) {}
            }
        }
        return doc.body().html();
    }

    private void requireNotHtml(byte[] content) throws IOException {
        int len = Math.min(content.length, 512);
        String preview = new String(content, 0, len, StandardCharsets.UTF_8)
            .replaceFirst("^\uFEFF", "").stripLeading().toLowerCase(Locale.ROOT);
        if (preview.startsWith("<!doctype") || preview.startsWith("<html")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "다운로드한 내용이 HTML 페이지입니다. "
                + "GitHub/GitLab 파일 링크를 사용하거나 Raw URL을 직접 입력해 주세요.");
        }
    }

    private PinnedRemoteFetch.Target validateUrl(String url) {
        if (url == null || url.isBlank()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "URL을 입력해 주세요.");
        String lower = url.toLowerCase(Locale.ROOT);
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "http:// 또는 https:// URL만 허용합니다.");
        }
        try {
            URI parsed = URI.create(url);
            if (parsed.getUserInfo() != null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "URL에 자격 증명(userinfo)을 포함할 수 없습니다.");
            String host = parsed.getHost();
            if (host == null || host.isBlank() || parsed.getPort() > 65535) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "유효하지 않은 URL입니다.");
            }
            try {
                return PinnedRemoteFetch.resolvePublic(parsed);
            } catch (java.net.UnknownHostException e) {
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                    "호스트를 찾을 수 없습니다: " + host, e);
            } catch (IOException e) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "내부 네트워크 주소는 허용되지 않습니다.");
            }
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "유효하지 않은 URL입니다.", e);
        }
    }

    private byte[] downloadFromUrl(String url) throws IOException {
        return downloadFromUrl(PinnedRemoteFetch.localTarget(URI.create(url)));
    }

    private byte[] downloadFromUrl(PinnedRemoteFetch.Target target) throws IOException {
        try {
            PinnedRemoteFetch.Response response = remoteDownloader.download(target);
            if (response.status() >= 300 && response.status() < 400) {
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                    "URL이 리다이렉트됩니다 (HTTP " + response.status() + "). "
                    + "GitHub/GitLab 파일 링크를 사용하거나 Raw URL을 직접 입력해 주세요.");
            }
            if (response.status() < 200 || response.status() >= 300) {
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                    "다운로드 실패: HTTP " + response.status());
            }
            return response.body();
        } catch (java.net.SocketTimeoutException | PinnedRemoteFetch.TimeoutException e) {
            throw new ResponseStatusException(HttpStatus.GATEWAY_TIMEOUT,
                "URL 다운로드 시간이 초과되었습니다 (15초).", e);
        } catch (PinnedRemoteFetch.BodyTooLargeException e) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE,
                "파일 크기가 최대 허용량(" + (MAX_DOWNLOAD_BYTES / 1024 / 1024) + "MB)을 초과했습니다.", e);
        } catch (java.net.http.HttpTimeoutException e) {
            throw new ResponseStatusException(HttpStatus.GATEWAY_TIMEOUT,
                "URL 다운로드 시간이 초과되었습니다 (15초).", e);
        } catch (IOException e) {
            if (Thread.currentThread().isInterrupted()) throw e;
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "URL 다운로드 중 통신 오류가 발생했습니다.", e);
        }
    }

    @FunctionalInterface
    private interface RemoteDownloader {
        PinnedRemoteFetch.Response download(PinnedRemoteFetch.Target target) throws IOException;
    }

    private static PinnedRemoteFetch.Response downloadPinned(PinnedRemoteFetch.Target target) throws IOException {
        return PinnedRemoteFetch.fetch(target, DOWNLOAD_TIMEOUT, MAX_DOWNLOAD_BYTES);
    }

    private static final class HttpClientDownloader implements RemoteDownloader {
        private final HttpClient client;

        private HttpClientDownloader(HttpClient client) {
            this.client = client;
        }

        @Override
        public PinnedRemoteFetch.Response download(PinnedRemoteFetch.Target target) throws IOException {
            HttpRequest request = HttpRequest.newBuilder(target.uri()).timeout(DOWNLOAD_TIMEOUT).GET().build();
            CompletableFuture<HttpResponse<byte[]>> future = null;
            try {
                future = client.sendAsync(request, info -> {
                    int status = info.statusCode();
                    ResponseStatusException failure = status < 200 || status >= 300
                        ? new ResponseStatusException(HttpStatus.BAD_GATEWAY, "다운로드 실패: HTTP " + status) : null;
                    return new DownloadBodySubscriber(failure);
                });
                HttpResponse<byte[]> response = future.get(DOWNLOAD_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
                return new PinnedRemoteFetch.Response(200, response.body(), null);
            } catch (java.util.concurrent.TimeoutException e) {
                if (future != null) future.cancel(true);
                throw new PinnedRemoteFetch.TimeoutException();
            } catch (ExecutionException e) {
                Throwable cause = e.getCause();
                if (cause instanceof ResponseStatusException response) throw response;
                if (cause instanceof java.net.http.HttpTimeoutException timeout) throw timeout;
                if (cause instanceof IOException io) throw io;
                throw new IOException("URL 다운로드 중 오류가 발생했습니다.", cause);
            } catch (InterruptedException e) {
                if (future != null) future.cancel(true);
                Thread.currentThread().interrupt();
                throw new IOException("다운로드가 중단되었습니다.", e);
            }
        }

    }

    private static final class DownloadBodySubscriber implements HttpResponse.BodySubscriber<byte[]> {
        private final CompletableFuture<byte[]> body = new CompletableFuture<>();
        private final ByteArrayOutputStream output = new ByteArrayOutputStream();
        private final ResponseStatusException failure;
        private Flow.Subscription subscription;

        private DownloadBodySubscriber(ResponseStatusException failure) {
            this.failure = failure;
        }

        @Override
        public CompletionStage<byte[]> getBody() {
            return body;
        }

        @Override
        public void onSubscribe(Flow.Subscription subscription) {
            this.subscription = subscription;
            if (failure != null) {
                body.completeExceptionally(failure);
                subscription.cancel();
            } else {
                subscription.request(1);
            }
        }

        @Override
        public void onNext(List<ByteBuffer> buffers) {
            if (body.isDone()) return;
            long bytes = output.size();
            for (ByteBuffer buffer : buffers) bytes += buffer.remaining();
            if (bytes > MAX_DOWNLOAD_BYTES) {
                body.completeExceptionally(new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE,
                    "파일 크기가 최대 허용량(" + (MAX_DOWNLOAD_BYTES / 1024 / 1024) + "MB)을 초과했습니다."));
                subscription.cancel();
            } else {
                for (ByteBuffer buffer : buffers) {
                    byte[] chunk = new byte[buffer.remaining()];
                    buffer.get(chunk);
                    output.writeBytes(chunk);
                }
                subscription.request(1);
            }
        }

        @Override
        public void onError(Throwable error) {
            body.completeExceptionally(error);
        }

        @Override
        public void onComplete() {
            if (!body.isDone()) body.complete(output.toByteArray());
        }
    }

    private Map<String, byte[]> buildChapterEntries(DocxToMarkdownConverter.Output output, String base) {
        String[] lines = output.markdown().split("\n", -1);

        List<Integer> h2Positions = new ArrayList<>();
        List<String> h2Titles    = new ArrayList<>();
        for (int i = 0; i < lines.length; i++) {
            if (lines[i].startsWith("## ")) {
                h2Positions.add(i);
                String heading = markdownService.toHtml(lines[i], false, false);
                h2Titles.add(Jsoup.parseBodyFragment(heading).select("h2").text());
            }
        }

        Map<String, byte[]> entries = new LinkedHashMap<>();

        if (h2Positions.isEmpty()) {
            // ## 없으면 단일 파일로 처리
            entries.put(base + ".md", output.markdown().getBytes(StandardCharsets.UTF_8));
            entries.putAll(output.images());
            return entries;
        }

        // ── 표지 파일 (## 이전 내용 + 목차) ─────────────────────────────────
        StringBuilder cover = new StringBuilder();
        for (int i = 0; i < h2Positions.get(0); i++) {
            cover.append(lines[i]).append("\n");
        }
        List<String> chapterFiles = new ArrayList<>();
        for (int i = 0; i < h2Titles.size(); i++) {
            chapterFiles.add(String.format("%02d_%s.md", i + 1, toSlug(h2Titles.get(i))));
        }

        cover.append("\n## 목차\n\n");
        for (int i = 0; i < h2Titles.size(); i++) {
            cover.append(String.format("%d. [%s](%s)\n", i + 1, escapeText(h2Titles.get(i)), chapterFiles.get(i)));
        }
        entries.put("00_" + base + ".md", cover.toString().getBytes(StandardCharsets.UTF_8));

        // ── 챕터 파일 ────────────────────────────────────────────────────────
        for (int i = 0; i < h2Positions.size(); i++) {
            int from = h2Positions.get(i);
            int to   = (i + 1 < h2Positions.size()) ? h2Positions.get(i + 1) : lines.length;
            StringBuilder chapter = new StringBuilder();
            for (int j = from; j < to; j++) {
                chapter.append(lines[j]).append("\n");
            }
            entries.put(chapterFiles.get(i), chapter.toString().getBytes(StandardCharsets.UTF_8));
        }

        // ── 이미지 ────────────────────────────────────────────────────────────
        entries.putAll(output.images());
        return entries;
    }

    private String toSlug(String title) {
        String slug = title.trim()
            .replaceAll("[\\s]+", "_")
            .replaceAll("[/\\\\:*?\"<>|]", "")
            .replaceAll("_+", "_")
            .replaceAll("^_|_$", "");
        if (slug.isEmpty()) return "chapter";
        int length = slug.codePointCount(0, slug.length());
        return length > 50 ? slug.substring(0, slug.offsetByCodePoints(0, 50)) : slug;
    }

    private byte[] createZip(Map<String, byte[]> entries) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(bos)) {
            for (Map.Entry<String, byte[]> e : entries.entrySet()) {
                zos.putNextEntry(new ZipEntry(e.getKey()));
                zos.write(e.getValue());
                zos.closeEntry();
            }
        }
        return bos.toByteArray();
    }

    // ── ZIP 변환 ─────────────────────────────────────────────────────────────

    private ConvertResult convertZip(byte[] zipBytes, String format, ConvertOptions options) throws IOException {
        ZipExtractor.ExtractionResult extraction = zipExtractor.extract(zipBytes);
        Path basePath = extraction.baseDir();
        Path mdFile = extraction.mainMdFile();

        try {
            if (mdFile == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "ZIP 파일 안에 .md 파일이 없습니다.");
            String markdown = decodeMarkdown(Files.readAllBytes(mdFile));
            LocalImagePaths imagePaths = new LocalImagePaths(basePath, mdFile.getParent());
            return convertMarkdown(markdown, format, options, imagePaths, baseName(mdFile.getFileName().toString()));
        } finally {
            zipExtractor.cleanup(basePath);
        }
    }

    // ── 핵심 변환 로직 ────────────────────────────────────────────────────────

    private ConvertResult convertMarkdown(String markdown, String format,
                                         ConvertOptions options, LocalImagePaths imagePaths, String baseName) throws IOException {
        return convertMarkdown(markdown, format, options, imagePaths, baseName, null);
    }

    private ConvertResult convertMarkdown(String markdown, String format,
                                         ConvertOptions options, LocalImagePaths imagePaths, String baseName,
                                         String baseUrl) throws IOException {
        if (markdown != null && markdown.startsWith("\uFEFF")) markdown = markdown.substring(1);
        if (markdown == null || markdown.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "변환할 Markdown 내용을 입력해 주세요.");
        }
        List<ConvertWarning> warnings = new ArrayList<>();
        String html = markdownService.toHtml(markdown, options.isGenerateToc(), options.isNumberHeadings());
        if (baseUrl != null) {
            html = resolveRelativeImgSrc(html, baseUrl);
        }

        byte[] fileBytes;
        String contentType;
        String fileName;

        if ("docx".equalsIgnoreCase(format)) {
            fileBytes = docxConverter.convert(html, options, imagePaths, warnings);
            contentType = "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
            fileName = baseName + ".docx";
        } else {
            fileBytes = pdfConverter.convert(html, options, imagePaths, warnings);
            contentType = "application/pdf";
            fileName = baseName + ".pdf";
        }

        String jobId = UUID.randomUUID().toString();
        ConvertResult result = new ConvertResult();
        result.setJobId(jobId);
        result.setDownloadUrl("/api/download/" + jobId);
        result.setFileBytes(fileBytes);
        result.setFileName(fileName);
        result.setContentType(contentType);
        result.setWarnings(warnings);

        return resultStore.put(result);
    }

    // ── 다운로드 ──────────────────────────────────────────────────────────────

    public ConvertResult getResult(String jobId) {
        return resultStore.get(jobId);
    }

    public ConversionResultStore.Download getDownload(String jobId) {
        return resultStore.download(jobId);
    }

    public List<ConvertWarning> getWarnings(String jobId) {
        return resultStore.getWarnings(jobId);
    }

    // ── 미리보기 ─────────────────────────────────────────────────────────────

    public String preview(String markdown, boolean numberHeadings) {
        String html = markdownService.toHtml(markdown, false, numberHeadings);
        return Jsoup.clean(html, Safelist.relaxed()
            .addTags("div", "span", "hr", "del")
            .addAttributes("div", "class")
            .addAttributes("span", "class")
            .addAttributes("p", "class")
            .addAttributes("a", "class"));
    }

    private String baseName(String fileName) {
        int dot = fileName.lastIndexOf('.');
        String base = (dot > 0 ? fileName.substring(0, dot) : fileName)
            .replaceAll("[\\p{Cntrl}/\\\\:*?\"<>|]", "").trim();
        return base.isEmpty() ? "document" : base;
    }

    private String uploadName(MultipartFile file, String... extensions) {
        if (file.isEmpty()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "빈 파일은 변환할 수 없습니다.");
        String raw = file.getOriginalFilename();
        if (raw == null || raw.isBlank()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "파일 이름이 필요합니다.");
        int separator = Math.max(raw.lastIndexOf('/'), raw.lastIndexOf('\\'));
        String name = raw.substring(separator + 1);
        String lower = name.toLowerCase(Locale.ROOT);
        if (Arrays.stream(extensions).noneMatch(lower::endsWith)) {
            throw new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE,
                "지원하지 않는 파일 형식입니다. " + String.join(", ", extensions) + " 파일만 지원합니다.");
        }
        return name;
    }

    private String decodeMarkdown(byte[] content) {
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(content)).toString();
        } catch (CharacterCodingException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Markdown 파일은 올바른 UTF-8 텍스트여야 합니다.", e);
        }
    }

}
