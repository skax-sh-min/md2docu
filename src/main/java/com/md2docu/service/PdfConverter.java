package com.md2docu.service;

import com.md2docu.model.ConvertOptions;
import com.md2docu.model.ConvertWarning;
import com.md2docu.model.UserSettings;
import com.md2docu.util.FontFamilies;
import com.md2docu.util.ImageResolver;
import com.md2docu.util.ImageResolver.LocalImagePaths;
import com.md2docu.util.PageLayout;
import com.md2docu.util.ResourceUri;
import com.openhtmltopdf.outputdevice.helper.ExternalResourceControlPriority;
import com.openhtmltopdf.outputdevice.helper.ExternalResourceType;
import com.openhtmltopdf.pdfboxout.PdfRendererBuilder;
import org.jsoup.Jsoup;
import org.jsoup.helper.W3CDom;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.safety.Cleaner;
import org.jsoup.safety.Safelist;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.logging.Logger;
import java.util.stream.Collectors;

@Service
public class PdfConverter {

    private static final Logger log = Logger.getLogger(PdfConverter.class.getName());
    private static final String PDF_STATIC_CSS = loadCss();

    private static String loadCss() {
        try (InputStream is = PdfConverter.class.getResourceAsStream("/pdf-style.css")) {
            if (is == null) {
                log.warning("pdf-style.css 를 클래스패스에서 찾을 수 없음 — 정적 스타일 없이 PDF 렌더링됨");
                return "";
            }
            return new String(is.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            log.warning("pdf-style.css 읽기 실패 — " + e.getMessage());
            return "";
        }
    }

    private final ImageResolver imageResolver;
    private final UserSettingsService settingsService;
    private final FontService fontService;

    public PdfConverter(ImageResolver imageResolver, UserSettingsService settingsService,
                        FontService fontService) {
        this.imageResolver = imageResolver;
        this.settingsService = settingsService;
        this.fontService = fontService;
    }

    public byte[] convert(String html, ConvertOptions options, LocalImagePaths imagePaths, List<ConvertWarning> warnings) throws IOException {
        UserSettings snapshot = new UserSettings(settingsService.get());
        PageLayout.Layout layout = PageLayout.validate(options.getPageSize(), options.getPageOrientation(), snapshot);
        var fontFamilies = FontFamilies.parse(snapshot.getBodyFontFamily());
        Document sanitized = sanitizeForPdf(html);
        var koreanCharacters = sanitized.text().codePoints()
            .filter(codePoint -> Character.UnicodeScript.of(codePoint) == Character.UnicodeScript.HANGUL)
            .boxed().collect(Collectors.toSet());
        processImages(sanitized, options, imagePaths, warnings);
        processLinks(sanitized, options, warnings);
        String fullHtml = wrapHtml(sanitized.body().html(), buildCss(options, snapshot, layout, FontFamilies.toCss(fontFamilies)));

        Document jsoupDoc = Jsoup.parse(fullHtml);
        jsoupDoc.outputSettings().syntax(Document.OutputSettings.Syntax.xml);

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        PdfRendererBuilder builder = new PdfRendererBuilder();
        builder.useFastMode();

        builder.useExternalResourceAccessControl(
            (uri, type) -> type == ExternalResourceType.IMAGE_RASTER && uri != null && uri.startsWith("data:image/"),
            ExternalResourceControlPriority.RUN_AFTER_RESOLVING_URI);

        builder.withW3cDocument(new W3CDom().fromJsoup(jsoupDoc), "/");
        builder.toStream(out);
        try (var renderer = builder.buildPdfRenderer(); var fonts = fontService.registration()) {
            if (!fonts.register(renderer, warnings, fontFamilies, koreanCharacters)) {
                warnings.add(ConvertWarning.pdfKoreanFontUnavailable());
            }
            renderer.layout();
            renderer.createPDF();
        }

        return out.toByteArray();
    }

    private Document sanitizeForPdf(String html) {
        // Resource processors validate URIs after structural cleaning.
        Safelist safelist = Safelist.relaxed()
            .addTags("div", "span", "hr", "del", "table", "thead", "tbody", "tr", "th", "td")
            .addAttributes(":all", "class", "id")
            .removeProtocols("img", "src", "http", "https")
            .removeProtocols("a", "href", "ftp", "http", "https", "mailto");
        return new Cleaner(safelist).clean(Jsoup.parseBodyFragment(html));
    }

    private void processImages(Document document, ConvertOptions options, LocalImagePaths imagePaths,
                               List<ConvertWarning> warnings) {
        for (Element image : document.select("img")) {
            if (!options.isIncludeImages()) {
                image.replaceWith(new Element("span").addClass("img-removed").text("[이미지 제외됨]"));
                continue;
            }

            String src = image.attr("src").strip();
            URI uri = ResourceUri.parse(src);
            String dataUri = null;
            int warningCount = warnings.size();
            if (src.isEmpty()) {
                warnings.add(ConvertWarning.imageNotFound(src));
            } else if (!isAllowedImageUri(uri, src)) {
                warnings.add(ConvertWarning.unsupportedResource(src));
            } else {
                String resolvedSrc = uri == null || uri.getScheme() == null ? src
                    : uri.getScheme().toLowerCase(Locale.ROOT) + src.substring(src.indexOf(':'));
                dataUri = imageResolver.resolveToBase64DataUri(resolvedSrc, imagePaths, warnings,
                    options.getRemoteImageTimeout());
            }

            if (dataUri != null) {
                image.attr("src", dataUri);
                Element table = image.closest("table");
                if (table != null) table.addClass("image-table");
            } else {
                if (warnings.size() == warningCount) {
                    warnings.add(ConvertWarning.imageNotFound(src));
                }
                image.replaceWith(new Element("span").addClass("img-error")
                    .text("[이미지 로드 실패: " + ConvertWarning.imageTarget(src) + "]"));
            }
        }
    }

    private void processLinks(Document document, ConvertOptions options, List<ConvertWarning> warnings) {
        for (Element link : document.select("a")) {
            if ("ignore".equals(options.getLinkStrategy())) {
                link.tagName("span").removeAttr("href");
                continue;
            }
            if (!link.hasAttr("href")) continue;

            String href = link.attr("href").strip();
            URI uri = ResourceUri.parse(href);
            if (!ResourceUri.isAllowedLink(uri)) {
                warnings.add(ConvertWarning.unsupportedResource(href));
                link.tagName("span").removeAttr("href");
            } else if (href.startsWith("#")) {
                link.attr("href", "#" + uri.getFragment());
            } else if ("warn".equals(options.getLinkStrategy()) && uri.getScheme() == null) {
                warnings.add(ConvertWarning.attachmentNotFound(href));
                link.appendText(" ").appendElement("span").addClass("attach-warn")
                    .text("[⚠ 첨부파일 미포함: " + href + "]");
                link.tagName("span").removeAttr("href");
            } else {
                link.attr("href", href);
            }
        }
    }

    private boolean isAllowedImageUri(URI uri, String src) {
        if (src.regionMatches(true, 0, "data:", 0, 5)) {
            int comma = src.indexOf(',');
            if (comma < 0) return false;
            String header = src.substring(0, comma).toLowerCase(Locale.ROOT);
            return header.startsWith("data:image/") && header.endsWith(";base64");
        }
        if (uri == null) return false;
        if (uri.getScheme() == null) {
            return uri.getRawAuthority() == null && uri.getPath() != null && !uri.getPath().isEmpty();
        }
        String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
        if ("http".equals(scheme) || "https".equals(scheme)) {
            return ResourceUri.hasAllowedHost(uri);
        }
        return false;
    }

    private String wrapHtml(String body, String css) {
        return "<!DOCTYPE html>\n<html>\n<head>\n<meta charset=\"UTF-8\"/>\n"
            + "<style>\n" + css + "</style>\n"
            + "</head>\n<body>\n" + body + "\n</body>\n</html>";
    }

    private String buildCss(ConvertOptions options, UserSettings s, PageLayout.Layout layout, String fontFamilyCss) {
        String margin = layout.topMm() + "mm " + layout.rightMm() + "mm "
                      + layout.bottomMm() + "mm " + layout.leftMm() + "mm";
        double imageHeight = Math.max(1, (layout.heightMm() - layout.topMm() - layout.bottomMm()) * 72.0 / 25.4 - 16);
        String orientation = "landscape".equalsIgnoreCase(options.getPageOrientation()) ? " landscape" : "";
        return "@page { size: " + options.getPageSize().toUpperCase(Locale.ROOT) + orientation + "; margin: " + margin + "; }\n"
            + "body { margin: 0; font-family: " + fontFamilyCss + "; font-size: " + s.getBodyFontSizePt() + "pt; line-height: " + s.getLineHeight() + "; color: #333; }\n"
            + "h1 { font-size: " + s.getH1FontSizePt() + "pt; }\n"
            + "h2 { font-size: " + s.getH2FontSizePt() + "pt; }\n"
            + "h3 { font-size: " + s.getH3FontSizePt() + "pt; }\n"
            + "h4 { font-size: " + s.getH4FontSizePt() + "pt; }\n"
            + "h5 { font-size: " + s.getH5FontSizePt() + "pt; }\n"
            + "h6 { font-size: " + s.getH6FontSizePt() + "pt; }\n"
            + "pre, code { font-size: " + s.getCodeFontSizePt() + "pt; }\n"
            + PDF_STATIC_CSS
            + "\npre, code { font-family: 'Courier New', " + fontFamilyCss + ", monospace; }\n"
            + "\n.image-table { table-layout: fixed; }\n"
            + "\nimg { max-height: " + imageHeight + "pt; }\n";
    }

}
