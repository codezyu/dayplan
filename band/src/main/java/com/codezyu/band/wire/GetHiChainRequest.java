/*  Copyright (C) 2024 Damien Gaignon, Martin.JM

    This file is part of Gadgetbridge.

    Gadgetbridge is free software: you can redistribute it and/or modify
    it under the terms of the GNU Affero General Public License as published
    by the Free Software Foundation, either version 3 of the License, or
    (at your option) any later version.

    Gadgetbridge is distributed in the hope that it will be useful,
    but WITHOUT ANY WARRANTY; without even the implied warranty of
    MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
    GNU Affero General Public License for more details.

    You should have received a copy of the GNU Affero General Public License
    along with this program.  If not, see <https://www.gnu.org/licenses/>. */
// Adapted for Band, December 2026. See NOTICE.md for modifications and original sources.
package com.codezyu.band.wire;

import org.json.JSONObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.security.SecureRandom;


public class GetHiChainRequest extends Request {
    private static final Logger LOG = LoggerFactory.getLogger(GetHiChainRequest.class);
    // Attributs used along all operation
    private DeviceConfig.HiChain.Request req = null;
    private byte operationCode = 0x02;
    private byte step;
    private byte[] authIdSelf = null;
    private byte[] authIdPeer = null;
    private byte[] randSelf = null;
    private byte[] randPeer = null;
    private long requestId = 0x00;
    private JSONObject json = null;
    private byte[] sessionKey = null;
    // Attributs used once
    private byte[] seed = null;
    private byte[] challenge = null;
    private byte[] psk = null;

    // The user needs to confirm the pairing request on the device itself.
    private final int firstAuthenticateTimeout = 30 * 1000;
    private final int authenticateTimeout = 5000;

    public GetHiChainRequest(PairIdentity support, boolean firstConnection) {
        super(support);
        this.serviceId = DeviceConfig.id;
        this.commandId = DeviceConfig.HiChain.id;
        if (firstConnection) {
            setupTimeoutUntilNext(firstAuthenticateTimeout);
            operationCode = 0x01;
        } else {
            setupTimeoutUntilNext(authenticateTimeout);
        }
        this.step = 0x01;
    }

    public GetHiChainRequest(Request prevReq) {
        super(prevReq.supportProvider);
        this.serviceId = DeviceConfig.id;
        this.commandId = DeviceConfig.HiChain.id;
        GetHiChainRequest hcReq = (GetHiChainRequest)prevReq;
        this.req = hcReq.req;
        this.requestId = (Long)hcReq.requestId;
        this.operationCode = (byte)hcReq.operationCode;
        this.step = (byte)hcReq.step;
        this.authIdSelf = hcReq.authIdSelf;
        this.authIdPeer = hcReq.authIdPeer;
        this.randSelf = hcReq.randSelf;
        this.randPeer = hcReq.randPeer;
        this.psk = hcReq.psk;
        this.json = hcReq.json;
        this.sessionKey = hcReq.sessionKey;
    }

    @Override
    public List<byte[]> createRequest() throws RequestCreationException {
        if (requestId == 0x00) {
            requestId = System.currentTimeMillis();
        }


        if (req == null) req = new DeviceConfig.HiChain.Request(
                operationCode,
                requestId,
                supportProvider.getAndroidId(),
                HuaweiConstants.GROUP_ID
        );
        HuaweiPacket packet = null;
        int messageId = step;
        try {
            if (step == 0x01) {
                seed = new byte[32];
                new SecureRandom().nextBytes(seed);
                randSelf = new byte[16];
                new SecureRandom().nextBytes(randSelf);
                DeviceConfig.HiChain.Request.StepOne stepOne = req.new StepOne(paramsProvider, messageId, randSelf, seed );
                packet = stepOne;
            } else if (step == 0x02) {
                byte[] message = ByteBuffer
                        .allocate(randPeer.length + randSelf.length + authIdSelf.length + authIdPeer.length)
                        .put(randSelf)
                        .put(randPeer)
                        .put(authIdPeer)
                        .put(authIdSelf)
                        .array();
                byte[] selfToken = CryptoUtils.calcHmacSha256(psk, message);
                DeviceConfig.HiChain.Request.StepTwo stepTwo = req.new StepTwo(paramsProvider, messageId, selfToken);
                packet = stepTwo;
            } else if (step == 0x03) {
                byte[] salt = ByteBuffer
                    .allocate( randSelf.length + randPeer.length)
                    .put(randSelf)
                    .put(randPeer)
                    .array();
                byte[] info = "hichain_iso_session_key".getBytes(StandardCharsets.UTF_8);
                sessionKey = CryptoUtils.hkdfSha256(psk, salt, info, 32);

                if (operationCode == 0x01) {
                    byte[] nonce = new byte[12];
                    new SecureRandom().nextBytes(nonce);
                    challenge = new byte[16];
                    new SecureRandom().nextBytes(challenge);
                    byte[] aad = "hichain_iso_exchange".getBytes(StandardCharsets.UTF_8);
                    byte[] encData = CryptoUtils.encryptAES_GCM_NoPad(challenge, sessionKey, nonce, aad); //aesGCMNoPadding encrypt(sessionKey as key, challenge to encrypt, nonce as iv)
                    DeviceConfig.HiChain.Request.StepThree stepThree = req.new StepThree(paramsProvider, messageId, nonce, encData);
                    packet = stepThree;
                } else {
                    step += 0x01;
                }
            }
            if (step == 0x04) {

                byte[] nonce = new byte[12];
                new SecureRandom().nextBytes(nonce);
                byte[] input = new byte[]{0x00, 0x00, 0x00, 0x00};
                byte[] aad = "hichain_iso_result".getBytes(StandardCharsets.UTF_8);
                byte[] encResult = CryptoUtils.encryptAES_GCM_NoPad(input, sessionKey, nonce, aad);
                DeviceConfig.HiChain.Request.StepFour stepFour = req.new StepFour(paramsProvider, messageId, nonce, encResult);
                packet = stepFour;

            }

            return packet.serialize();
        } catch (Exception e) {
            // TODO: Make exception explicit
            throw new RequestCreationException("HiChain exception", e);
        }
        //return null;
    }

    @Override
    protected void processResponse() throws ResponseParseException {
        if (!(receivedPacket instanceof DeviceConfig.HiChain.Response))
            throw new ResponseTypeMismatchException(receivedPacket, DeviceConfig.HiChain.Response.class);

        DeviceConfig.HiChain.Response response = (DeviceConfig.HiChain.Response)receivedPacket;
        if (response.errorCode != 0) {
            throw new ResponseParseException("Got errorCode " +  response.errorCode);
        }
        step = response.step;


        try {
            if (step == 0x04) {
                if (operationCode == 0x01) {

                    GetHiChainRequest nextRequest = new GetHiChainRequest(supportProvider, false);

                    this.nextRequest(nextRequest);
                } else {

                    byte[] salt = ByteBuffer
                        .allocate( randSelf.length + randPeer.length)
                        .put(randSelf)
                        .put(randPeer)
                        .array();
                    byte[] info = "hichain_return_key".getBytes(StandardCharsets.UTF_8);
                    byte[] key = CryptoUtils.hkdfSha256(sessionKey, salt, info, 32);

                    paramsProvider.setSecretKey(key);
                }
            } else {
                if (step == 0x01) {
                    byte[] key = null;
                    authIdSelf = supportProvider.getAndroidId();
                    authIdPeer = response.step1Data.peerAuthId;
                    randPeer = response.step1Data.isoSalt;
                    byte[] peerToken = response.step1Data.token;
                    // GeneratePsk
                    if (operationCode == 0x01) {
                        String pinCodeHexStr = GB.hexdump(paramsProvider.getPinCode());
                        byte[] pinCode = pinCodeHexStr.getBytes(StandardCharsets.UTF_8);
                        key = CryptoUtils.digest(pinCode);
                    } else {
                        key = supportProvider.getSecretKey();
                    }
                    psk = CryptoUtils.calcHmacSha256(key, seed);
                    byte[] message = ByteBuffer
                        .allocate(randPeer.length + randSelf.length + authIdSelf.length + authIdPeer.length)
                        .put(randPeer)
                        .put(randSelf)
                        .put(authIdSelf)
                        .put(authIdPeer)
                        .array();
                    byte[] tokenCheck = CryptoUtils.calcHmacSha256(psk, message);
                    if (!Arrays.equals(peerToken, tokenCheck)) {

                        throw new RequestCreationException("Peer token mismatch");
                    } else {

                    }
                } else if (step == 0x02) {
                    byte[] returnCodeMac = response.step2Data.returnCodeMac;
                    byte[] returnCodeMacCheck = CryptoUtils.calcHmacSha256(psk, new byte[]{0x00, 0x00, 0x00, 0x00});
                    if (!Arrays.equals(returnCodeMacCheck, returnCodeMac)) {

                        throw new RequestCreationException("Response mismatch");
                    } else {

                    }
                } else if (step == 0x03) {
                    if (operationCode == 0x01) {
                        byte[] nonce = response.step3Data.nonce;
                        byte[] encAuthToken = response.step3Data.encAuthToken;
                        byte[] authToken = CryptoUtils.decryptAES_GCM_NoPad(encAuthToken, sessionKey, nonce, challenge);
                        supportProvider.setSecretKey(authToken);

                    }
                }
                this.step += 0x01;
                GetHiChainRequest nextRequest = new GetHiChainRequest(this);

                this.nextRequest(nextRequest);
            }
        } catch (Exception e) {
            // TODO: Specify exceptions
            throw new ResponseParseException(e);
        }
    }
}
