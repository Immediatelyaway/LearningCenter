package io.lingua.workspace.ai;

import java.nio.file.Path;

/** Provided only by the packaged service. The client cannot supply filesystem paths. */
@FunctionalInterface
public interface LinkedRecognitionMedia {
    Path require(long user, String key, long size);
}
