package io.github.lunasaw.gbproxy.client.transmit.request.message;

import io.github.lunasaw.gbproxy.client.transmit.request.ClientXmlRequestProcessor;
import lombok.Getter;
import lombok.Setter;
import org.springframework.stereotype.Component;

/** 客户端 MESSAGE 请求处理器。 */
@Component("clientMessageRequestProcessor")
@Getter
@Setter
public class ClientMessageRequestProcessor extends ClientXmlRequestProcessor {
    public static final String METHOD = "MESSAGE";
    private String method = METHOD;
}
