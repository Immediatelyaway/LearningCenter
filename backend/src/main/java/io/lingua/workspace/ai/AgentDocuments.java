package io.lingua.workspace.ai;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;

final class AgentDocuments {
    private static final String W = "http://schemas.openxmlformats.org/wordprocessingml/2006/main";
    private static final String PACKAGE_REL = "http://schemas.openxmlformats.org/package/2006/relationships";
    private static final String OFFICE_REL = "http://schemas.openxmlformats.org/officeDocument/2006/relationships/";
    private static final String DOCX_TYPE = "application/vnd.openxmlformats-officedocument.wordprocessingml.";
    private static final int MAX_SOURCE_TEXT = 100_000;
    private static final Pattern HEADING = Pattern.compile("^(#{1,6})\\s+(.+)$");
    private static final Pattern ITEM = Pattern.compile("^([-+*]|[0-9]{1,6}[.)])\\s+(.+)$");
    private static final Pattern INLINE = Pattern.compile("\\*\\*([^*]+)\\*\\*|\\x60([^\\x60]+)\\x60|\\[([^\\]]+)]\\(([^)]+)\\)");
    private static final String FENCE = String.valueOf((char) 96).repeat(3);
    private static final HexFormat HEX = HexFormat.of();

    record Document(String title, String markdown) {
        Document {
            title = title.strip();
            if (title.isEmpty()) title = "学习资料";
            if (title.length() > 100) title = title.substring(0, title.offsetByCodePoints(0, Math.min(title.codePointCount(0, title.length()), 80)));
            markdown = markdown.strip();
        }

        String filename(String extension) {
            String clean = title.replaceAll("[\\p{Cntrl}/\\\\:*?\"<>|]", "_").strip();
            if (clean.isEmpty() || clean.equals(".") || clean.equals("..")) clean = "学习资料";
            return clean + "." + extension;
        }

        String content() {
            if (markdown.lines().findFirst().orElse("").strip().equals("# " + title)) return markdown + "\n";
            return "# " + title + "\n\n" + markdown + "\n";
        }
    }

    private AgentDocuments() {}

    static String mediaType(byte[] data) {
        if (signature(data, "ffd8ff")) return "image/jpeg";
        if (signature(data, "89504e470d0a1a0a")) return "image/png";
        if (signature(data, "474946383761") || signature(data, "474946383961")) return "image/gif";
        if (signature(data, "52494646") && data.length >= 12) {
            String riff = new String(data, 8, 4, StandardCharsets.US_ASCII);
            if (riff.equals("WEBP")) return "image/webp";
            if (riff.equals("WAVE")) return "audio/wav";
        }
        if (signature(data, "494433") || signature(data, "fffb")) return "audio/mpeg";
        if (signature(data, "4f676753")) return "audio/ogg";
        if (signature(data, "255044462d")) return "application/pdf";
        return "application/octet-stream";
    }

    static String attachmentText(AgentChatStore.AttachmentInput file) {
        if (file.content() == null) return "";
        if ("TEXT".equals(file.kind())) return file.content();
        if (!file.name().toLowerCase(Locale.ROOT).endsWith(".docx")) return "";
        try {
            byte[] archive = Base64.getDecoder().decode(file.content());
            try (var zip = new ZipInputStream(new ByteArrayInputStream(archive))) {
                int expanded = 4 * 1024 * 1024;
                for (int entry = 0; entry < 150; entry++) {
                    ZipEntry current = zip.getNextEntry();
                    if (current == null) break;
                    byte[] data = zip.readNBytes(expanded + 1);
                    expanded -= data.length;
                    if (expanded < 0) return "";
                    if ("word/document.xml".equals(current.getName())) return wordText(data);
                }
            }
        } catch (IOException | IllegalArgumentException | XMLStreamException invalid) {
            return "";
        }
        return "";
    }

    private static String wordText(byte[] xml) throws XMLStreamException {
        var factory = XMLInputFactory.newFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty("javax.xml.stream.isSupportingExternalEntities", false);
        var reader = factory.createXMLStreamReader(new ByteArrayInputStream(xml));
        var text = new StringBuilder();
        try {
            while (reader.hasNext() && text.length() < MAX_SOURCE_TEXT) {
                int event = reader.next();
                if (event == XMLStreamConstants.START_ELEMENT && W.equals(reader.getNamespaceURI())) {
                    if (reader.getLocalName().equals("t")) text.append(reader.getElementText());
                    else if (reader.getLocalName().equals("br")) text.append('\n');
                    else if (reader.getLocalName().equals("tab")) text.append('\t');
                } else if (event == XMLStreamConstants.END_ELEMENT && W.equals(reader.getNamespaceURI())
                        && reader.getLocalName().equals("p")) text.append('\n');
            }
        } finally {
            reader.close();
        }
        int end = Math.min(MAX_SOURCE_TEXT, text.length());
        if (end > 0 && Character.isHighSurrogate(text.charAt(end - 1))) end--;
        return text.substring(0, end).strip();
    }

    static byte[] word(Document document) {
        var content = new StringBuilder();
        boolean code = false;
        int numberId = 1;
        String previousList = "";
        var lists = new StringBuilder();
        for (String line : document.content().lines().toList()) {
            if (line.stripLeading().startsWith(FENCE)) {
                code = !code;
                continue;
            }
            if (line.isBlank() && !code) {
                previousList = "";
                continue;
            }
            var heading = HEADING.matcher(line);
            var item = ITEM.matcher(line.stripLeading());
            if (code) {
                paragraph(content, "Code", 0, plainRun(line, false, true));
                previousList = "";
            } else if (heading.matches()) {
                int level = heading.group(1).length();
                String style = content.isEmpty() && level == 1 ? "Title" : "Heading" + level;
                paragraph(content, style, 0, inline(heading.group(2)));
                previousList = "";
            } else if (item.matches()) {
                boolean numbered = Character.isDigit(item.group(1).charAt(0));
                String kind = numbered ? "ordered" : "bullet";
                if (!kind.equals(previousList)) {
                    numberId++;
                    lists.append("<w:num w:numId=\"").append(numberId).append("\"><w:abstractNumId w:val=\"")
                            .append(numbered ? 1 : 0).append("\"/>");
                    if (numbered) {
                        String marker = item.group(1);
                        lists.append("<w:lvlOverride w:ilvl=\"0\"><w:startOverride w:val=\"")
                                .append(Integer.parseInt(marker.substring(0, marker.length() - 1))).append("\"/></w:lvlOverride>");
                    }
                    lists.append("</w:num>");
                }
                paragraph(content, "Normal", numberId, inline(item.group(2)));
                previousList = kind;
            } else {
                paragraph(content, "Normal", 0, inline(line.replaceFirst("^>\\s*", "")));
                previousList = "";
            }
        }
        try {
            var bytes = new ByteArrayOutputStream();
            try (var zip = new ZipOutputStream(bytes)) {
                entry(zip, "[Content_Types].xml", """
                        <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                        <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
                        <Default Extension="xml" ContentType="application/xml"/>
                        <Override PartName="/word/document.xml" ContentType="%sdocument.main+xml"/>
                        <Override PartName="/word/styles.xml" ContentType="%sstyles+xml"/>
                        <Override PartName="/word/numbering.xml" ContentType="%snumbering+xml"/></Types>
                        """.formatted(DOCX_TYPE, DOCX_TYPE, DOCX_TYPE));
                entry(zip, "_rels/.rels", relationships(relation("rId1", "officeDocument", "word/document.xml")));
                entry(zip, "word/_rels/document.xml.rels", relationships(relation("rId1", "styles", "styles.xml")
                        + relation("rId2", "numbering", "numbering.xml")));
                entry(zip, "word/document.xml", "<w:document xmlns:w=\"" + W + "\"><w:body>" + content
                        + "<w:sectPr><w:pgSz w:w=\"12240\" w:h=\"15840\"/><w:pgMar w:top=\"1440\" w:right=\"1440\""
                        + " w:bottom=\"1440\" w:left=\"1440\" w:header=\"720\" w:footer=\"720\" w:gutter=\"0\"/></w:sectPr>"
                        + "</w:body></w:document>");
                entry(zip, "word/styles.xml", styles());
                entry(zip, "word/numbering.xml", "<w:numbering xmlns:w=\"" + W + "\">"
                        + abstractList(0, "bullet", "•") + abstractList(1, "decimal", "%1.") + lists + "</w:numbering>");
            }
            return bytes.toByteArray();
        } catch (IOException failure) {
            throw new IllegalStateException("Unable to create Word document", failure);
        }
    }

    private static String relationships(String entries) {
        return "<Relationships xmlns=\"" + PACKAGE_REL + "\">" + entries + "</Relationships>";
    }

    private static String relation(String id, String type, String target) {
        return "<Relationship Id=\"" + id + "\" Type=\"" + OFFICE_REL + type + "\" Target=\"" + target + "\"/>";
    }

    private static String styles() {
        var styles = new StringBuilder("<w:styles xmlns:w=\"" + W + "\">");
        styles.append("""
                <w:style w:type="paragraph" w:default="1" w:styleId="Normal"><w:name w:val="Normal"/>
                <w:pPr><w:spacing w:after="120" w:line="264" w:lineRule="auto"/></w:pPr>
                <w:rPr><w:rFonts w:ascii="Times New Roman" w:hAnsi="Times New Roman" w:eastAsia="Noto Sans CJK SC"/>
                <w:sz w:val="24"/><w:szCs w:val="24"/></w:rPr></w:style>
                <w:style w:type="paragraph" w:styleId="Title"><w:name w:val="Title"/><w:basedOn w:val="Normal"/>
                <w:pPr><w:keepNext/><w:spacing w:after="180"/></w:pPr><w:rPr><w:b/><w:sz w:val="36"/></w:rPr></w:style>
                <w:style w:type="paragraph" w:styleId="Code"><w:name w:val="Code"/><w:basedOn w:val="Normal"/>
                <w:pPr><w:spacing w:after="0"/></w:pPr></w:style>
                """);
        for (int level = 1; level <= 6; level++) {
            styles.append("""
                    <w:style w:type="paragraph" w:styleId="Heading%d"><w:name w:val="heading %d"/><w:basedOn w:val="Normal"/>
                    <w:pPr><w:keepNext/><w:spacing w:before="180" w:after="120"/><w:outlineLvl w:val="%d"/></w:pPr>
                    <w:rPr><w:b/><w:sz w:val="%d"/></w:rPr></w:style>
                    """.formatted(level, level, level - 1, level == 1 ? 30 : 26));
        }
        return styles.append("</w:styles>").toString();
    }

    private static String abstractList(int id, String format, String pattern) {
        return """
                <w:abstractNum w:abstractNumId="%d"><w:multiLevelType w:val="singleLevel"/>
                <w:lvl w:ilvl="0"><w:start w:val="1"/><w:numFmt w:val="%s"/><w:lvlText w:val="%s"/><w:lvlJc w:val="left"/>
                <w:pPr><w:tabs><w:tab w:val="num" w:pos="540"/></w:tabs><w:ind w:left="540" w:hanging="270"/></w:pPr>
                </w:lvl></w:abstractNum>
                """.formatted(id, format, pattern);
    }

    private static void paragraph(StringBuilder document, String style, int num, String runs) {
        document.append("<w:p><w:pPr><w:pStyle w:val=\"").append(style).append("\"/>");
        if (num > 0) document.append("<w:numPr><w:ilvl w:val=\"0\"/><w:numId w:val=\"").append(num).append("\"/></w:numPr>");
        document.append("</w:pPr>").append(runs).append("</w:p>");
    }

    private static String inline(String text) {
        var matches = INLINE.matcher(text);
        var xml = new StringBuilder();
        int offset = 0;
        while (matches.find()) {
            xml.append(plainRun(text.substring(offset, matches.start()), false, false));
            if (matches.group(1) != null) xml.append(plainRun(matches.group(1), true, false));
            else if (matches.group(2) != null) xml.append(plainRun(matches.group(2), false, true));
            else xml.append(plainRun(matches.group(3) + " (" + matches.group(4) + ")", false, false));
            offset = matches.end();
        }
        return xml.append(plainRun(text.substring(offset), false, false)).toString();
    }

    private static String plainRun(String text, boolean bold, boolean code) {
        if (text.isEmpty()) return "";
        String properties = bold ? "<w:rPr><w:b/></w:rPr>" : code
                ? "<w:rPr><w:rFonts w:ascii=\"Courier New\" w:hAnsi=\"Courier New\"/></w:rPr>" : "";
        var safe = new StringBuilder();
        text.codePoints().filter(c -> c == 9 || c >= 32 && c <= 0xd7ff || c >= 0xe000 && c <= 0xfffd || c >= 0x10000)
                .forEach(safe::appendCodePoint);
        String value = safe.toString().replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
        return "<w:r>" + properties + "<w:t xml:space=\"preserve\">" + value + "</w:t></w:r>";
    }

    private static boolean signature(byte[] data, String hex) {
        byte[] magic = HEX.parseHex(hex);
        if (data.length < magic.length) return false;
        for (int i = 0; i < magic.length; i++) if (data[i] != magic[i]) return false;
        return true;
    }

    private static void entry(ZipOutputStream zip, String name, String xml) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(xml.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }
}
