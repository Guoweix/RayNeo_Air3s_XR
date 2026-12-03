package com.xrdesk;

import android.accessibilityservice.AccessibilityService;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.graphics.Bitmap;
import android.hardware.HardwareBuffer;
import android.net.Uri;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Log;

import java.io.IOException;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

final class DeskScreenshot {
    static final String DIRECTORY = Environment.DIRECTORY_PICTURES + "/XR Desk";
    private static final Executor WRITER = Executors.newSingleThreadExecutor();

    private DeskScreenshot() {}

    static void capture(XrInputService service, int displayId, Consumer<String> report) {
        try {
            service.takeScreenshot(displayId, WRITER, new AccessibilityService.TakeScreenshotCallback() {
                @Override public void onSuccess(AccessibilityService.ScreenshotResult result) {
                    String message;
                    try (HardwareBuffer buffer = result.getHardwareBuffer()) {
                        Bitmap hardware = Bitmap.wrapHardwareBuffer(buffer, result.getColorSpace());
                        if (hardware == null) throw new IOException("Unable to read screenshot");
                        try {
                            Bitmap pixels = hardware.copy(Bitmap.Config.ARGB_8888, false);
                            if (pixels == null) throw new IOException("Unable to copy screenshot");
                            try {
                                save(service.getContentResolver(), pixels);
                            } finally {
                                pixels.recycle();
                            }
                        } finally {
                            hardware.recycle();
                        }
                        message = "截屏已保存到相册 · XR Desk";
                    } catch (IOException | RuntimeException failure) {
                        Log.w(XrInputService.TAG, "Could not save glasses screenshot", failure);
                        message = "截屏保存失败";
                    }
                    complete(service, report, message);
                }

                @Override public void onFailure(int error) {
                    Log.w(XrInputService.TAG, "Glasses screenshot failed: " + error);
                    String message;
                    switch (error) {
                        case AccessibilityService.ERROR_TAKE_SCREENSHOT_INVALID_DISPLAY:
                            message = "眼镜副屏已断开";
                            break;
                        case AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT:
                            message = "截屏太频繁，请稍后重试";
                            break;
                        case AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW:
                            message = "当前画面受保护，无法截屏";
                            break;
                        case AccessibilityService.ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS:
                            message = "请先启用 XR Desk 无障碍服务";
                            break;
                        default:
                            message = "眼镜副屏截屏失败";
                    }
                    complete(service, report, message);
                }
            });
        } catch (SecurityException failure) {
            Log.w(XrInputService.TAG, "Glasses screenshot permission unavailable", failure);
            complete(service, report, "请先启用 XR Desk 无障碍服务");
        }
    }

    private static void complete(XrInputService service, Consumer<String> report, String message) {
        service.getMainExecutor().execute(() -> report.accept(message));
    }

    private static void save(ContentResolver resolver, Bitmap pixels) throws IOException {
        String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.ROOT).format(new Date());
        ContentValues metadata = new ContentValues();
        metadata.put(MediaStore.Images.Media.DISPLAY_NAME, "XRDesk_" + stamp + ".png");
        metadata.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
        metadata.put(MediaStore.Images.Media.RELATIVE_PATH, DIRECTORY);
        metadata.put(MediaStore.Images.Media.IS_PENDING, 1);
        Uri image = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, metadata);
        if (image == null) throw new IOException("Unable to create gallery entry");
        boolean published = false;
        try {
            try (OutputStream output = resolver.openOutputStream(image)) {
                if (output == null || !pixels.compress(Bitmap.CompressFormat.PNG, 100, output)) {
                    throw new IOException("Unable to write PNG");
                }
            }
            ContentValues ready = new ContentValues();
            ready.put(MediaStore.Images.Media.IS_PENDING, 0);
            published = resolver.update(image, ready, null, null) == 1;
            if (!published) throw new IOException("Unable to publish gallery entry");
        } finally {
            if (!published) resolver.delete(image, null, null);
        }
    }
}
