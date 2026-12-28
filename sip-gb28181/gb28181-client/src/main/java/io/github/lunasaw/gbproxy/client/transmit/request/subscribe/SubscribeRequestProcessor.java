package io.github.lunasaw.gbproxy.client.transmit.request.subscribe;

import io.github.lunasaw.gbproxy.client.transmit.request.ClientXmlRequestProcessor;
import lombok.Getter;
import lombok.Setter;
import org.springframework.stereotype.Component;

/** 客户端 SUBSCRIBE 请求处理器。 */
@Component("clientSubscribeRequestProcessor")
@Getter
@Setter
public class SubscribeRequestProcessor extends ClientXmlRequestProcessor {
    public static final String METHOD = "SUBSCRIBE";
    private String method = METHOD;
}
