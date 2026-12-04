package org.briarproject.bramble.crypto;

import org.briarproject.bramble.api.crypto.CryptoComponent;
import org.briarproject.bramble.api.crypto.KeyPair;
import org.briarproject.bramble.api.identity.AJN_Role;
import org.briarproject.bramble.plugin.bluetooth.ajndiscovery.AJN_DiscoveryProtocolHandler;
import org.briarproject.bramble.plugin.bluetooth.ajndiscovery.AJN_DiscoveryProtocolHandler.ProtocolListener;
import org.briarproject.bramble.plugin.bluetooth.ajndiscovery.AJN_RoleProofManager;
import org.briarproject.bramble.plugin.bluetooth.ajndiscovery.AJN_RoleProofManager.RoleProof;
import org.briarproject.bramble.plugin.bluetooth.ajndiscovery.AJN_RoleProofManager.RoleVerificationStatus;
import org.briarproject.bramble.system.SystemClock;
import org.briarproject.bramble.test.BrambleTestCase;
import org.briarproject.bramble.test.TestSecureRandomProvider;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.briarproject.bramble.plugin.bluetooth.ajndiscovery.AJN_DiscoveryProtocolHandler.State.ACCEPTED;
import static org.briarproject.bramble.plugin.bluetooth.ajndiscovery.AJN_DiscoveryProtocolHandler.State.FAILED;
import static org.briarproject.bramble.plugin.bluetooth.ajndiscovery.AJN_DiscoveryProtocolHandler.State.HELLO_EXCHANGED;
import static org.briarproject.bramble.plugin.bluetooth.ajndiscovery.AJN_DiscoveryProtocolHandler.State.REJECTED;
import static org.briarproject.bramble.plugin.bluetooth.ajndiscovery.AJN_DiscoveryProtocolHandler.State.REQUEST_PENDING;
import static org.briarproject.bramble.plugin.bluetooth.ajndiscovery.AJN_DiscoveryProtocolHandler.State.ROLE_VERIFIED;
import static org.briarproject.bramble.plugin.bluetooth.ajndiscovery.AJN_RoleProofManager.RoleVerificationStatus.CLAIMED_UNVERIFIED;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class AJN_DiscoveryProtocolHandlerTest extends BrambleTestCase {

	private final CryptoComponent crypto =
			new CryptoComponentImpl(new TestSecureRandomProvider(), null);
	private final AJN_RoleProofManager proofs =
			new AJN_RoleProofManager(crypto, new SystemClock());
	private final AJN_DiscoveryProtocolHandler handler =
			new AJN_DiscoveryProtocolHandler(crypto, proofs);
	private final KeyPair localSignature = crypto.generateSignatureKeyPair();
	private final byte[] remoteNonce = new byte[16];
	private final RecordingListener listener = new RecordingListener();

	// Verifica handshake e prova valida anche quando arrivano nello stesso buffer.
	@Test
	public void testHandshakeAndProofFromSameStream() throws Exception {
		remoteNonce[0] = 42;
		RoleProof proof = remoteProof(handler.getLocalNonce());
		ByteArrayInputStream in = input("DISCOVERY_HELLO_ACK:"
				+ hex(remoteNonce) + ":session\n" + proofMessage(proof));
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		assertTrue(handler.performHandshake(in, out, true));
		assertEquals(HELLO_EXCHANGED, handler.getCurrentState());
		assertArrayEquals(remoteNonce, handler.getRemoteNonce());
		assertTrue(handler.exchangeAndVerifyRoleProof(in, out, AJN_Role.SANDBOX,
				localSignature, listener));
		assertEquals(ROLE_VERIFIED, handler.getCurrentState());
		assertEquals(AJN_Role.TRUSTED, listener.role);
		assertEquals(CLAIMED_UNVERIFIED, listener.status);
		assertArrayEquals(proof.getRawAuthorPublicKey(), listener.author);
		assertArrayEquals(proof.getRawAgreementPublicKey(), listener.agreement);
		assertNull(listener.error);
		handler.getAgreementSession();
		String sent = new String(out.toByteArray(), UTF_8);
		assertTrue(sent.startsWith("DISCOVERY_HELLO:" + hex(handler.getLocalNonce()) + ":"));
		assertTrue(sent.contains("\nAJN_PROOF_AUTH:SANDBOX:"));
	}

	// Verifica che il destinatario risponda con un ACK contenente il proprio nonce.
	@Test
	public void testResponderHandshake() throws Exception {
		remoteNonce[0] = 5;
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		assertTrue(handler.performHandshake(input("DISCOVERY_HELLO:"
				+ hex(remoteNonce) + ":session\n"), out, false));
		assertArrayEquals(remoteNonce, handler.getRemoteNonce());
		assertTrue(new String(out.toByteArray(), UTF_8).startsWith(
				"DISCOVERY_HELLO_ACK:" + hex(handler.getLocalNonce()) + ":"));
		assertEquals(HELLO_EXCHANGED, handler.getCurrentState());
	}

	// Verifica che messaggi e nonce malformati interrompano l'handshake.
	@Test
	public void testMalformedHandshakeFails() throws Exception {
		try {
			handler.performHandshake(input("DISCOVERY_HELLO_ACK:xyz:session\n"),
					new ByteArrayOutputStream(), true);
			fail("Il nonce malformato deve essere rifiutato");
		} catch (IOException expected) {
			assertEquals(FAILED, handler.getCurrentState());
		}
	}

	// Verifica che una prova firmata per un nonce diverso non apra la sessione.
	@Test
	public void testInvalidProofFails() throws Exception {
		byte[] wrongNonce = handler.getLocalNonce();
		wrongNonce[0] ^= 1;
		ByteArrayInputStream in = input("DISCOVERY_HELLO_ACK:"
				+ hex(remoteNonce) + ":session\n" + proofMessage(remoteProof(wrongNonce)));
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		assertTrue(handler.performHandshake(in, out, true));
		assertFalse(handler.exchangeAndVerifyRoleProof(in, out, AJN_Role.SANDBOX,
				localSignature, listener));
		assertEquals(FAILED, handler.getCurrentState());
		assertEquals("Verifica prova AJN fallita", listener.error);
		try {
			handler.getAgreementSession();
			fail("La prova non valida non deve creare una sessione");
		} catch (IllegalStateException expected) {
			assertNull(listener.role);
		}
	}

	// Verifica i messaggi di richiesta, decisione e handoff e i relativi stati.
	@Test
	public void testContactMessages() throws Exception {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		handler.sendContactRequest(out, "Alice", "Ciao");
		assertEquals(REQUEST_PENDING, handler.getCurrentState());
		handler.sendContactResponse(out, true);
		assertEquals(ACCEPTED, handler.getCurrentState());
		handler.sendContactResponse(out, false);
		assertEquals(REJECTED, handler.getCurrentState());
		handler.sendBriarBapInit(out, "commitment");
		assertEquals("CONTACT_REQUEST:Alice:Ciao\nCONTACT_RESPONSE:ACCEPTED\n"
						+ "CONTACT_RESPONSE:REJECTED\nBRIAR_BAP_INIT:commitment\n",
				new String(out.toByteArray(), UTF_8));
	}

	private RoleProof remoteProof(byte[] nonce) throws Exception {
		KeyPair signature = crypto.generateSignatureKeyPair();
		KeyPair agreement = crypto.generateAgreementKeyPair();
		return proofs.createRoleProof(AJN_Role.TRUSTED, nonce, signature.getPrivate(),
				signature.getPublic().getEncoded(), agreement.getPublic().getEncoded());
	}

	private String proofMessage(RoleProof proof) {
		return "AJN_PROOF_AUTH:" + proof.getClaimedRole() + ":" + proof.getTimestamp()
				+ ":" + hex(proof.getRawAuthorPublicKey()) + ":"
				+ hex(proof.getRawAgreementPublicKey()) + ":"
				+ hex(proof.getSignature()) + "\n";
	}

	private ByteArrayInputStream input(String message) {
		return new ByteArrayInputStream(message.getBytes(UTF_8));
	}

	private String hex(byte[] bytes) {
		StringBuilder result = new StringBuilder();
		for (byte b : bytes) result.append(String.format("%02x", b & 0xff));
		return result.toString();
	}

	private static class RecordingListener implements ProtocolListener {
		private AJN_Role role;
		private byte[] author, agreement;
		private RoleVerificationStatus status;
		private String error;

		@Override
		public void onRoleVerified(AJN_Role role, byte[] author, byte[] agreement,
				RoleVerificationStatus status) {
			this.role = role;
			this.author = author;
			this.agreement = agreement;
			this.status = status;
		}

		@Override
		public void onContactRequestReceived(String alias, String message) { }

		@Override
		public void onContactResponseReceived(boolean accepted) { }

		@Override
		public void onError(String message) {
			error = message;
		}
	}
}
