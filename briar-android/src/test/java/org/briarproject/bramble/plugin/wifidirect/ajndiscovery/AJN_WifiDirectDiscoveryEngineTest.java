package org.briarproject.bramble.plugin.wifidirect.ajndiscovery;

import android.app.Application;

import org.briarproject.bramble.util.StringUtils;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.HashMap;
import java.util.Map;

import static org.briarproject.bramble.plugin.wifidirect.ajndiscovery.AJN_WifiDirectDiscoveryEngine.PROTOCOL_VERSION;
import static org.briarproject.bramble.plugin.wifidirect.ajndiscovery.AJN_WifiDirectDiscoveryEngine.isDiscoveryDomain;
import static org.briarproject.bramble.plugin.wifidirect.ajndiscovery.AJN_WifiDirectDiscoveryEngine.parseTxtRecordToken;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, manifest = Config.NONE, application = Application.class)
public class AJN_WifiDirectDiscoveryEngineTest {

	@Test
	public void testOnlyAjnServiceDomainIsAccepted() {
		assertTrue(isDiscoveryDomain("ajn_discovery._briar_ajn._tcp.local."));
		assertTrue(isDiscoveryDomain("AJN_DISCOVERY._BRIAR_AJN._TCP.LOCAL"));
		assertFalse(isDiscoveryDomain("other._briar_ajn._tcp.local."));
		assertFalse(isDiscoveryDomain("ajn_discovery._other._tcp.local."));
		assertFalse(isDiscoveryDomain(null));
	}

	@Test
	public void testParseTxtRecordTokenValid() throws Exception {
		byte[] token = new byte[] { 0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07 };
		Map<String, String> txtRecord = new HashMap<>();
		txtRecord.put("v", PROTOCOL_VERSION);
		txtRecord.put("t", StringUtils.toHexString(token));

		byte[] extracted = parseTxtRecordToken(txtRecord);
		assertArrayEquals(token, extracted);
	}

	@Test
	public void testParseTxtRecordTokenInvalidVersion() {
		Map<String, String> txtRecord = new HashMap<>();
		txtRecord.put("v", "01");
		txtRecord.put("t", "01020304050607");

		assertNull(parseTxtRecordToken(txtRecord));
	}

	@Test
	public void testParseTxtRecordTokenNullOrEmpty() {
		assertNull(parseTxtRecordToken(null));
		assertNull(parseTxtRecordToken(new HashMap<>()));
	}

	@Test
	public void testParseTxtRecordTokenInvalidTokenLength() {
		Map<String, String> txtRecord = new HashMap<>();
		txtRecord.put("v", PROTOCOL_VERSION);
		txtRecord.put("t", "12345"); // Not 14 hex chars

		assertNull(parseTxtRecordToken(txtRecord));
	}
}
