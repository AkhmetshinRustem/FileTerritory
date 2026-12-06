package org.fileterritory.android;

import java.nio.ByteBuffer;
import java.nio.charset.Charset;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

enum TextEncoding {
    UTF8("UTF-8"),
    UTF8_BOM("UTF-8", 0xef, 0xbb, 0xbf),
    UTF16_LE("UTF-16LE", 0xff, 0xfe),
    UTF16_BE("UTF-16BE", 0xfe, 0xff),
    WINDOWS_1251("windows-1251"), WINDOWS_1252("windows-1252"), KOI8_R("KOI8-R"),
    CP866("IBM866"), ISO_8859_1("ISO-8859-1"), ISO_8859_5("ISO-8859-5"),
    SHIFT_JIS("Shift_JIS"), GB18030("GB18030");

    private final String charset;
    private final int[] bom;

    TextEncoding(String charset, int... bom) {
        this.charset = charset;
        this.bom = bom;
    }

    static TextEncoding detect(byte[] data) {
        for (TextEncoding encoding : values()) {
            if (encoding.bom.length > 0 && encoding.matches(data)) return encoding;
        }
        return UTF8;
    }

    static boolean isTextSample(byte[] data) {
        TextEncoding encoding = detect(data);
        var text = java.nio.CharBuffer.allocate(data.length);
        var result = Charset.forName(encoding.charset).newDecoder().decode(
                ByteBuffer.wrap(data, encoding.bom.length, data.length - encoding.bom.length), text, false);
        if (result.isError()) return false;
        text.flip();
        return text.chars().noneMatch(ch -> Character.isISOControl(ch)
                && ch != '\n' && ch != '\r' && ch != '\t' && ch != '\f');
    }

    private boolean matches(byte[] data) {
        if (data.length < bom.length) return false;
        for (int i = 0; i < bom.length; i++) if ((data[i] & 255) != bom[i]) return false;
        return true;
    }

    String decode(byte[] data) throws CharacterCodingException {
        return Charset.forName(charset).newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(data, matches(data) ? bom.length : 0, data.length - (matches(data) ? bom.length : 0))).toString();
    }

    byte[] encode(String text) throws CharacterCodingException {
        ByteBuffer content = Charset.forName(charset).newEncoder().encode(java.nio.CharBuffer.wrap(text));
        byte[] data = new byte[bom.length + content.remaining()];
        for (int i = 0; i < bom.length; i++) data[i] = (byte) bom[i];
        content.get(data, bom.length, content.remaining());
        if (content.hasArray()) java.util.Arrays.fill(content.array(), (byte) 0);
        return data;
    }

    String label() { return this == UTF8_BOM ? "UTF-8 BOM" : charset; }
}
