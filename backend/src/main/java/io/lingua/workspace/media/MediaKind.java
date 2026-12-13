package io.lingua.workspace.media;

import io.lingua.workspace.common.ApiException;
import java.util.Locale;
import java.util.Set;

public enum MediaKind {
    VIDEO, AUDIO;

    private static final Set<String> VIDEO_EXTENSIONS = Set.of("mp4", "mov", "mkv", "webm", "m4v");
    private static final Set<String> AUDIO_EXTENSIONS = Set.of("mp3", "m4a", "wav", "ogg", "flac", "aac", "opus");

    public static MediaKind fromFilename(String filename) {
        int dot = filename.lastIndexOf('.');
        String extension = dot > 0 ? filename.substring(dot + 1).toLowerCase(Locale.ROOT) : "";
        if (AUDIO_EXTENSIONS.contains(extension)) return AUDIO;
        if (VIDEO_EXTENSIONS.contains(extension)) return VIDEO;
        throw ApiException.badRequest("INVALID_MEDIA_FORMAT", "请选择 MP4、MOV、MKV、WebM 视频或 MP3、M4A、WAV、OGG、FLAC、AAC、Opus 音频");
    }
}
