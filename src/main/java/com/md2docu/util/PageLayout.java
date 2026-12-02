package com.md2docu.util;

import com.md2docu.model.UserSettings;
import java.util.Locale;

public final class PageLayout {
    public static final int MIN_BODY_WIDTH_MM = 180;
    public static final int MIN_BODY_HEIGHT_MM = 250;

    private PageLayout() {}

    public static void validateAll(UserSettings settings) {
        validate("A4", settings);
        validate("LETTER", settings);
    }

    public static void validate(String pageSize, UserSettings settings) {
        validate(pageSize, "portrait", settings);
    }

    public static Layout validate(String pageSize, String orientation, UserSettings settings) {
        double width;
        double height;
        if ("A4".equalsIgnoreCase(pageSize)) {
            width = 210;
            height = 297;
        } else if ("LETTER".equalsIgnoreCase(pageSize)) {
            width = 215.9;
            height = 279.4;
        } else {
            throw new InvalidLayoutException("지원하지 않는 페이지 크기입니다: " + pageSize);
        }
        boolean landscape = "landscape".equalsIgnoreCase(orientation);
        if (!landscape && !"portrait".equalsIgnoreCase(orientation)) {
            throw new InvalidLayoutException("지원하지 않는 용지 방향입니다: " + orientation);
        }
        Layout layout = landscape
            ? new Layout(height, width, settings.getMarginLeftMm(), settings.getMarginTopMm(),
                settings.getMarginRightMm(), settings.getMarginBottomMm())
            : new Layout(width, height, settings.getMarginTopMm(), settings.getMarginRightMm(),
                settings.getMarginBottomMm(), settings.getMarginLeftMm());
        double bodyWidth = layout.widthMm() - layout.leftMm() - layout.rightMm();
        double bodyHeight = layout.heightMm() - layout.topMm() - layout.bottomMm();
        int minWidth = landscape ? MIN_BODY_HEIGHT_MM : MIN_BODY_WIDTH_MM;
        int minHeight = landscape ? MIN_BODY_WIDTH_MM : MIN_BODY_HEIGHT_MM;
        if (bodyWidth < minWidth || bodyHeight < minHeight) {
            throw new InvalidLayoutException(String.format(Locale.ROOT,
                "%s의 본문 영역 %.1f×%.1fmm는 최소 %d×%dmm보다 작습니다. 여백을 줄이거나 출력 설정을 기본값으로 복원한 뒤 저장하세요.",
                pageSize, bodyWidth, bodyHeight, minWidth, minHeight));
        }
        return layout;
    }

    public record Layout(double widthMm, double heightMm, int topMm, int rightMm, int bottomMm, int leftMm) {}

    public static final class InvalidLayoutException extends IllegalArgumentException {
        private InvalidLayoutException(String message) { super(message); }
    }
}
