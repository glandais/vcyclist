package io.github.glandais.engine.gpx;

import static org.junit.Assert.assertEquals;

import java.nio.charset.StandardCharsets;
import org.junit.Test;

/** Parsing the bytes of a file, from Java and in the shortest form. */
public class GpxParserBytesJavaTest {

    @Test
    public void bytesAreDecodedByTheLibrary() {
        String xml = "<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?>"
                + "<gpx version=\"1.1\" xmlns=\"http://www.topografix.com/GPX/1/1\">"
                + "<metadata><name>Col d'Èze été</name></metadata></gpx>";
        byte[] bytes = xml.getBytes(StandardCharsets.ISO_8859_1);

        assertEquals("Col d'Èze été", GpxParserJvm.parse(bytes).getName());
        assertEquals("Col d'Èze été", GpxParserJvm.parse(bytes, false).getName());
    }
}
