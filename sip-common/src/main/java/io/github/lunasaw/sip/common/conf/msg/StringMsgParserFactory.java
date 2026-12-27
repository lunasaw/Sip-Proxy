package io.github.lunasaw.sip.common.conf.msg;

import gov.nist.javax.sip.message.SIPMessage;
import gov.nist.javax.sip.parser.MessageParser;
import gov.nist.javax.sip.parser.MessageParserFactory;
import gov.nist.javax.sip.stack.SIPTransactionStack;

/** The parser is stateless. TCP receive evidence lives only on its own input stream. */
public class StringMsgParserFactory implements MessageParserFactory {
    private static final StringMsgParser PARSER = new StringMsgParser();
    private static final MessageParser TRACKING_PARSER = (bytes, readBody, strict, listener) -> {
        TcpInboundStream stream = TcpInboundStream.from(listener);
        boolean complete = false;
        try {
            SIPMessage parsed = PARSER.parseSIPMessage(bytes, readBody, strict, listener);
            if (stream != null) {
                stream.onParsed(bytes, parsed);
            }
            complete = true;
            return parsed;
        } finally {
            if (!complete && stream != null) {
                stream.discard();
            }
        }
    };

    @Override
    public MessageParser createMessageParser(SIPTransactionStack stack) {
        return TRACKING_PARSER;
    }
}
