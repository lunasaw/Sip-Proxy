package io.github.lunasaw.gb28181.common.history;

import io.github.lunasaw.gb28181.common.history.AlarmHistory.Item;
import io.github.lunasaw.gb28181.common.history.AlarmHistory.Page;
import io.github.lunasaw.gb28181.common.history.AlarmHistory.Query;

import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import java.io.StringReader;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;

import static io.github.lunasaw.gb28181.common.history.AlarmHistory.COMMAND;
import static io.github.lunasaw.gb28181.common.history.AlarmHistory.DIALECT;
import static io.github.lunasaw.gb28181.common.history.AlarmHistory.require;

/** Strict, bounded XML codec for the optional AlarmHistory dialect. All serialized values are restricted ASCII. */
public final class AlarmHistoryXml {
    private AlarmHistoryXml() {}

    public static String write(Query query) {
        return "<Query>" + header(query.sn(), query.deviceId())
                + tag("StartAlarmTime", query.start()) + tag("EndAlarmTime", query.end())
                + tag("StartAlarmPriority", query.minPriority()) + tag("EndAlarmPriority", query.maxPriority())
                + tag("AlarmMethod", query.methods()) + tag("AlarmType", query.type()) + "</Query>";
    }

    public static String write(Page page) {
        var xml = new StringBuilder("<Response>").append(header(page.sn(), page.deviceId()))
                .append(tag("SumNum", page.total())).append(tag("Page", page.number()))
                .append("<AlarmList Num=\"").append(page.items().size()).append("\">");
        for (Item item : page.items()) {
            xml.append("<Item>").append(tag("EventID", item.eventId())).append(tag("DeviceID", item.channelId()))
                    .append(tag("AlarmTime", item.time())).append(tag("AlarmPriority", item.priority()))
                    .append(tag("AlarmMethod", item.method())).append(tag("AlarmType", item.type()))
                    .append(tag("State", item.state())).append("</Item>");
        }
        return xml.append("</AlarmList></Response>").toString();
    }

    private static String header(String sn, String target) {
        return tag("CmdType", COMMAND) + tag("Dialect", DIALECT) + tag("SN", sn) + tag("DeviceID", target);
    }

    private static String tag(String name, Object value) {
        return "<" + name + ">" + value + "</" + name + ">";
    }

    /** Convenience bridge for hosts that keep a bounded per-device log. Do not return a truncated window as complete. */
    public static List<String> answer(String xml, String owner, List<Item> records, Instant evictedThrough) {
        Query query = readQuery(xml);
        if (evictedThrough != null && !query.start().isAfter(evictedThrough)) {
            throw new IllegalStateException("AlarmHistory window unavailable");
        }
        return query.pages(owner, records).stream().map(AlarmHistoryXml::write).toList();
    }

    public static Query readQuery(String xml) {
        return parse(xml, "Query", r -> new Query(r.text("SN"), r.text("DeviceID"),
                r.instant("StartAlarmTime"), r.instant("EndAlarmTime"),
                r.number("StartAlarmPriority"), r.number("EndAlarmPriority"), r.text("AlarmMethod"), r.number("AlarmType")));
    }

    public static Page readPage(String xml) {
        return parse(xml, "Response", r -> {
            String sn = r.text("SN");
            String target = r.text("DeviceID");
            int total = r.number("SumNum");
            int number = r.number("Page");
            r.open("AlarmList", 1);
            require("Num".equals(r.xml.getAttributeLocalName(0)) && r.xml.getAttributeNamespace(0) == null);
            String count = r.xml.getAttributeValue(0);
            require(count.matches("[0-2]"));
            var items = new ArrayList<Item>();
            for (int i = 0; i < Integer.parseInt(count); i++) {
                r.open("Item", 0);
                String id = r.text("EventID");
                require(id.matches("[1-9][0-9]{0,18}"));
                items.add(new Item(Long.parseLong(id), r.text("DeviceID"), r.instant("AlarmTime"),
                        r.number("AlarmPriority"), r.number("AlarmMethod"), r.number("AlarmType"), r.text("State")));
                r.close("Item");
            }
            r.close("AlarmList");
            return new Page(sn, target, total, number, items);
        });
    }

    private interface Decoder<T> {
        T decode(Reader reader) throws XMLStreamException;
    }

    private static <T> T parse(String xml, String root, Decoder<T> decoder) {
        require(xml != null && xml.length() <= 4096 && !xml.contains("<!"));
        var factory = XMLInputFactory.newFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        try {
            var input = factory.createXMLStreamReader(new StringReader(xml));
            try {
                Reader reader = new Reader(input);
                reader.open(root, 0);
                require(COMMAND.equals(reader.text("CmdType")) && DIALECT.equals(reader.text("Dialect")));
                T decoded = decoder.decode(reader);
                reader.close(root);
                while (input.hasNext()) require(input.next() == XMLStreamConstants.END_DOCUMENT || input.isWhiteSpace());
                return decoded;
            } finally {
                input.close();
            }
        } catch (XMLStreamException | DateTimeParseException | NumberFormatException e) {
            throw new IllegalArgumentException("Malformed AlarmHistory XML");
        }
    }

    private record Reader(XMLStreamReader xml) {
        void open(String name, int attributes) throws XMLStreamException {
            require(xml.nextTag() == XMLStreamConstants.START_ELEMENT && name.equals(xml.getLocalName())
                    && xml.getNamespaceURI() == null && xml.getNamespaceCount() == 0 && xml.getAttributeCount() == attributes);
        }

        void close(String name) throws XMLStreamException {
            require(xml.nextTag() == XMLStreamConstants.END_ELEMENT && name.equals(xml.getLocalName()));
        }

        String text(String name) throws XMLStreamException {
            open(name, 0);
            return xml.getElementText();
        }

        int number(String name) throws XMLStreamException {
            String value = text(name);
            require(value.matches("0|[1-9][0-9]{0,2}"));
            return Integer.parseInt(value);
        }

        Instant instant(String name) throws XMLStreamException {
            String value = text(name);
            require(value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}T([01][0-9]|2[0-3]):[0-5][0-9]:[0-5][0-9]([.][0-9]{1,9})?Z"));
            return Instant.parse(value);
        }
    }
}
