package io.lingua.workspace.ai;

public interface TranslationBudget {
    boolean reserve(int characters, int limit);
}
