package io.github.lunasaw.sip.common.transmit.event.message;

import com.luna.common.text.StringTools;
import gov.nist.javax.sip.message.SIPRequest;
import io.github.lunasaw.sip.common.constant.Constant;
import io.github.lunasaw.sip.common.entity.DeviceSession;
import io.github.lunasaw.sip.common.transmit.ResponseCmd;
import io.github.lunasaw.sip.common.utils.XmlUtils;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.InitializingBean;

import javax.sip.RequestEvent;
import javax.sip.message.Response;
import java.nio.charset.Charset;

/**
 * @author weidian
 */
public abstract class MessageHandlerAbstract implements MessageHandler, InitializingBean {

    private final ThreadLocal<String> requestXml = new ThreadLocal<>();

    public static <T> T parseRequest(RequestEvent event, String charset, Class<T> clazz) {
        SIPRequest sipRequest = (SIPRequest) event.getRequest();
        byte[] rawContent = sipRequest.getRawContent();
        if (StringUtils.isBlank(charset)) {
            charset = Constant.UTF_8;
        }
        String xmlStr = StringTools.toEncodedString(rawContent, Charset.forName(charset));
        Object o = XmlUtils.parseObj(xmlStr, clazz);
        return (T) o;
    }

    public static String parseRequest(RequestEvent event, String charset) {
        SIPRequest sipRequest = (SIPRequest) event.getRequest();
        byte[] rawContent = sipRequest.getRawContent();
        if (StringUtils.isBlank(charset)) {
            charset = Constant.UTF_8;
        }
        return StringTools.toEncodedString(rawContent, Charset.forName(charset));
    }

    @Override
    public void afterPropertiesSet() {
        SipMessageRequestProcessorAbstract.addHandler(this);
    }

    @Override
    public void handForEvt(RequestEvent event) {

    }

    @Override
    public String getRootType() {
        return null;
    }

    public String getMethod() {
        return null;
    }

    @Override
    public String getCmdType() {
        return null;
    }

    @Override
    public void setXmlStr(String xmlStr) {
        if (xmlStr == null) {
            requestXml.remove();
        } else {
            requestXml.set(xmlStr);
        }
    }

    public String getXmlStr() {
        return requestXml.get();
    }

    @Override
    public void handleWithXml(RequestEvent event, String xml) {
        String previous = getXmlStr();
        setXmlStr(xml);
        try {
            handForEvt(event);
        } finally {
            setXmlStr(previous);
        }
    }

    public DeviceSession getDeviceSession(RequestEvent event) {

        return null;
    }

    public void responseAck(RequestEvent event) {
        ResponseCmd.sendResponse(Response.OK, "OK", event);
    }

    @Override
    public void responseAck(RequestEvent event, javax.sip.ServerTransaction serverTransaction) {
        if (serverTransaction != null) {
            // 使用预创建的事务
            ResponseCmd.sendResponse(Response.OK, "OK", event, serverTransaction);
        } else {
            // 降级到原有方法
            responseAck(event);
        }
    }

    public void responseError(RequestEvent event) {
        ResponseCmd.sendResponse(Response.SERVER_INTERNAL_ERROR, "SERVER ERROR", event);
    }

    public void responseError(RequestEvent event, Integer code, String error) {
        ResponseCmd.sendResponse(code, error, event);
    }

    @Override
    public void responseError(RequestEvent event, Integer code, String error, javax.sip.ServerTransaction serverTransaction) {
        if (serverTransaction != null) {
            // 使用预创建的事务
            ResponseCmd.sendResponse(code, error, event, serverTransaction);
        } else {
            // 降级到原有方法
            responseError(event, code, error);
        }
    }

    public <T> T parseXml(Class<T> clazz) {
        String xmlStr = getXmlStr();
        if (StringUtils.isBlank(xmlStr)) {
            return null;
        }
        return (T) XmlUtils.parseObj(xmlStr, clazz);
    }
}
