package io.lingua.workspace.ai;

final class AgentText {
    private AgentText() {}

    static String limit(String text,int max) {
        if (text == null) return "";
        if (text.length() <= max) return text;
        int end = Character.isHighSurrogate(text.charAt(max - 1)) ? max - 1 : max;
        return text.substring(0,end);
    }
}
