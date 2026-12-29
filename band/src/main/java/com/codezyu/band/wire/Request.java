// SPDX-License-Identifier: AGPL-3.0-or-later
package com.codezyu.band.wire;

import java.io.IOException;
import java.util.List;

/** Adapter for Gadgetbridge's authentication steps. BLE scheduling is handled by Kotlin. */
public abstract class Request {
    protected final PairIdentity supportProvider;
    protected final HuaweiPacket.ParamsProvider paramsProvider;
    public byte serviceId, commandId;
    public int timeoutMs = 10000;
    protected HuaweiPacket receivedPacket;
    protected HuaweiCrypto huaweiCrypto;
    private Request next;

    protected Request(PairIdentity identity) {
        supportProvider = identity;
        paramsProvider = identity.params;
    }
    protected void setupTimeoutUntilNext(int timeout) { timeoutMs = timeout; }
    protected void nextRequest(Request request) { next = request; }
    public abstract List<byte[]> createRequest() throws RequestCreationException;
    protected abstract void processResponse() throws ResponseParseException;
    public Request accept(HuaweiPacket packet) throws ResponseParseException {
        receivedPacket = packet;
        processResponse();
        return next;
    }
    static class RequestCreationException extends IOException {
        RequestCreationException(String message, Throwable cause) { super(message, cause); }
        RequestCreationException(String message) { super(message); }
        RequestCreationException(Throwable cause) { super(cause); }
    }
    static class ResponseParseException extends IOException {
        ResponseParseException(String message) { super(message); }
        ResponseParseException(Throwable cause) { super(cause); }
    }
    static class ResponseTypeMismatchException extends ResponseParseException {
        ResponseTypeMismatchException(HuaweiPacket packet, Class<?> expected) {
            super("Expected " + expected.getSimpleName() + ", got " + packet.getClass().getSimpleName());
        }
    }
}
