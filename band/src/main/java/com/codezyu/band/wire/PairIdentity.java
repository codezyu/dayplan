// SPDX-License-Identifier: AGPL-3.0-or-later
package com.codezyu.band.wire;

import java.nio.charset.StandardCharsets;

/** One locally enrolled Band. The persistent pairing secret and the connection key are distinct. */
public final class PairIdentity {
    public final HuaweiPacket.ParamsProvider params = new HuaweiPacket.ParamsProvider();
    private final String address, clientAddress, clientId;
    private byte[] secret;
    public PairIdentity(String address, String clientAddress, String clientId, byte[] secret) {
        this.address = address;
        this.clientAddress = clientAddress;
        this.clientId = clientId;
        this.secret = secret;
    }
    public String getDeviceMac() { return address; }
    public byte[] getMacAddress() { return clientAddress.getBytes(StandardCharsets.UTF_8); }
    public byte[] getSerial() {
        return clientAddress.replace(":", "").substring(6).getBytes(StandardCharsets.UTF_8);
    }
    public byte[] getAndroidId() { return clientId.getBytes(StandardCharsets.UTF_8); }
    public byte[] getSecretKey() { return secret; }
    public void setSecretKey(byte[] key) {
        secret = key;
        params.setSecretKey(key);
    }
}
