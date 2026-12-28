package io.github.lunasaw.gbproxy.client.transmit.response.notify;

import io.github.lunasaw.gbproxy.client.transmit.response.ClientAbstractSipResponseProcessor;
import javax.sip.ResponseEvent;
import javax.sip.header.CSeqHeader;
import javax.sip.message.Request;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/** 记录已匹配出站事务的通知应答，不记录对话标识和业务正文。 */
@Component("clientNotifyResponseProcessor")
@Slf4j
public class NotifyResponseProcessor extends ClientAbstractSipResponseProcessor {
    /** 事务附加信息，仅用于区分事件和无正文的状态通知。 */
    public record Notification(String command, boolean hasContent) {}

    @Override
    public String getMethod() {
        return Request.NOTIFY;
    }

    @Override
    public void process(ResponseEvent event) {
        var transaction = event.getClientTransaction();
        if (transaction == null || !(transaction.getApplicationData() instanceof Notification n)) return;
        var response = event.getResponse();
        var sequence = (CSeqHeader) response.getHeader(CSeqHeader.NAME);
        log.info("订阅通知应答: command={}, content={}, cseq={}, status={}",
            n.command(), n.hasContent(), sequence.getSeqNumber(), response.getStatusCode());
    }
}
