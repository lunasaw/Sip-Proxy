package io.github.lunasaw.gbproxy.server.ingress;

import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import java.io.ByteArrayInputStream;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import static javax.xml.stream.XMLStreamConstants.*;

/** Bounded, single-pass extraction. JAXB alone silently accepts repeated scalar elements. */
record AlarmFacts(String deviceId, String sn, String method, String type, String time, String priority) {
    static final int MAX_BODY_BYTES = 65_536;
    private static final Set<String> DIRECT = Set.of("CmdType", "DeviceID", "SN", "AlarmMethod", "AlarmTime", "AlarmPriority");

    static AlarmFacts read(byte[] body) {
        if (body == null || body.length == 0 || body.length > MAX_BODY_BYTES) {
            return null;
        }
        try {
            XMLInputFactory factory = XMLInputFactory.newDefaultFactory();
            factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
            factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
            var xml = factory.createXMLStreamReader(new ByteArrayInputStream(body));
            try {
                return read(xml);
            } finally {
                xml.close();
            }
        } catch (XMLStreamException | IllegalArgumentException malformed) {
            return null;
        }
    }

    private static AlarmFacts read(XMLStreamReader xml) throws XMLStreamException {
        Map<String, String> fields = new HashMap<>();
        int depth = 0;
        boolean info = false;
        boolean seenInfo = false;
        while (xml.hasNext()) {
            int token = xml.next();
            if (token == DTD || token == ENTITY_REFERENCE) {
                return null;
            }
            if (token == END_ELEMENT) {
                if (depth-- == 2) {
                    info = false;
                }
            } else if (token == START_ELEMENT) {
                String name = xml.getLocalName();
                if (++depth > 16 || xml.getNamespaceURI() != null) {
                    return null;
                }
                if (depth == 1 && !"Notify".equals(name)) {
                    return null;
                }
                if (depth == 2 && "Info".equals(name)) {
                    if (seenInfo) {
                        return null;
                    }
                    info = true;
                    seenInfo = true;
                } else if ((depth == 2 && DIRECT.contains(name))
                        || (depth == 3 && info && "AlarmType".equals(name))) {
                    String value = xml.getElementText();
                    depth--;
                    if (fields.putIfAbsent(name, value) != null || ("CmdType".equals(name) && !"Alarm".equals(value))) {
                        return null;
                    }
                }
            }
        }
        if (!"Alarm".equals(fields.get("CmdType"))) {
            return null;
        }
        return new AlarmFacts(fields.get("DeviceID"), fields.get("SN"), fields.get("AlarmMethod"),
                fields.get("AlarmType"), fields.get("AlarmTime"), fields.get("AlarmPriority"));
    }
}
