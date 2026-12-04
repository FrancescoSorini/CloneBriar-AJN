package org.briarproject.bramble.crypto;

import org.briarproject.bramble.api.contact.Contact;
import org.briarproject.bramble.api.contact.ContactExchangeManager;
import org.briarproject.bramble.api.contact.PendingContactId;
import org.briarproject.bramble.api.crypto.CryptoComponent;
import org.briarproject.bramble.api.crypto.KeyPair;
import org.briarproject.bramble.api.crypto.SecretKey;
import org.briarproject.bramble.api.identity.AJN_Role;
import org.briarproject.bramble.api.plugin.duplex.DuplexTransportConnection;
import org.briarproject.bramble.plugin.bluetooth.ajndiscovery.AJN_DiscoveryProtocolHandler;
import org.briarproject.bramble.plugin.bluetooth.ajndiscovery.AJN_DiscoveryProtocolHandler.AgreementSession;
import org.briarproject.bramble.plugin.bluetooth.ajndiscovery.AJN_KeyAgreementBridge;
import org.briarproject.bramble.plugin.bluetooth.ajndiscovery.AJN_RoleProofManager;
import org.briarproject.bramble.plugin.bluetooth.ajndiscovery.AJN_RoleProofManager.RoleProof;
import org.briarproject.bramble.plugin.bluetooth.ajndiscovery.AJN_RoleProofManager.RoleVerificationStatus;
import org.briarproject.bramble.system.SystemClock;
import org.briarproject.bramble.test.BrambleTestCase;
import org.briarproject.bramble.test.TestSecureRandomProvider;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.briarproject.bramble.test.TestUtils.getContact;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class AJN_DiscoveryAgreementTest extends BrambleTestCase {

	private final CryptoComponent crypto =
			new CryptoComponentImpl(new TestSecureRandomProvider(), null);
	private final AJN_RoleProofManager proofs =
			new AJN_RoleProofManager(crypto, new SystemClock());

	@Test
	public void testTwoSessionsDeriveSameKey() throws Exception {
		AJN_DiscoveryProtocolHandler alice = new AJN_DiscoveryProtocolHandler(crypto, proofs);
		AJN_DiscoveryProtocolHandler bob = new AJN_DiscoveryProtocolHandler(crypto, proofs);
		KeyPair aliceSignature = crypto.generateSignatureKeyPair();
		KeyPair bobSignature = crypto.generateSignatureKeyPair();
		PipedInputStream aliceIn = new PipedInputStream(8192);
		PipedInputStream bobIn = new PipedInputStream(8192);
		PipedOutputStream aliceOut = new PipedOutputStream(bobIn);
		PipedOutputStream bobOut = new PipedOutputStream(aliceIn);
		ExecutorService executor = Executors.newFixedThreadPool(2);
		try {
			Future<AgreementSession> a = executor.submit(() ->
					exchange(alice, aliceIn, aliceOut, aliceSignature, true));
			Future<AgreementSession> b = executor.submit(() ->
					exchange(bob, bobIn, bobOut, bobSignature, false));
			AgreementSession aliceSession = a.get(10, SECONDS);
			AgreementSession bobSession = b.get(10, SECONDS);

			RecordingExchange aliceExchange = new RecordingExchange();
			RecordingExchange bobExchange = new RecordingExchange();
			new AJN_KeyAgreementBridge(crypto, aliceExchange).performContactExchange(
					new ByteArrayInputStream(new byte[0]), new ByteArrayOutputStream(), aliceSession);
			new AJN_KeyAgreementBridge(crypto, bobExchange).performContactExchange(
					new ByteArrayInputStream(new byte[0]), new ByteArrayOutputStream(), bobSession);
			assertArrayEquals(aliceExchange.masterKey.getBytes(), bobExchange.masterKey.getBytes());
			assertTrue(aliceExchange.alice);
			assertFalse(bobExchange.alice);
			assertFalse(aliceExchange.verified);
			assertFalse(bobExchange.verified);
		} finally {
			aliceIn.close();
			bobIn.close();
			aliceOut.close();
			bobOut.close();
			executor.shutdownNow();
		}
	}

	private AgreementSession exchange(AJN_DiscoveryProtocolHandler handler,
			InputStream in, OutputStream out, KeyPair signature, boolean initiator)
			throws Exception {
		assertTrue(handler.performHandshake(in, out, initiator));
		assertTrue(handler.exchangeAndVerifyRoleProof(in, out, AJN_Role.SANDBOX,
				signature, new AJN_DiscoveryProtocolHandler.ProtocolListener() {
					@Override
					public void onRoleVerified(AJN_Role role, byte[] author,
							byte[] agreement, RoleVerificationStatus status) {
						assertEquals(RoleVerificationStatus.CLAIMED_UNVERIFIED, status);
						agreement[0] ^= 1;
					}

					@Override
					public void onContactRequestReceived(String alias, String message) { }

					@Override
					public void onContactResponseReceived(boolean accepted) { }

					@Override
					public void onError(String message) {
						fail(message);
					}
				}));
		return handler.getAgreementSession();
	}

	@Test
	public void testAgreementKeyIsCoveredBySignature() throws Exception {
		KeyPair signature = crypto.generateSignatureKeyPair();
		KeyPair agreement = crypto.generateAgreementKeyPair();
		byte[] nonce = new byte[16];
		RoleProof proof = proofs.createRoleProof(AJN_Role.TRUSTED, nonce,
				signature.getPrivate(), signature.getPublic().getEncoded(),
				agreement.getPublic().getEncoded());
		assertEquals(RoleVerificationStatus.CLAIMED_UNVERIFIED,
				proofs.verifyRoleProofStatus(proof, nonce));
		byte[] alteredAgreement = proof.getRawAgreementPublicKey().clone();
		alteredAgreement[0] ^= 1;
		RoleProof altered = new RoleProof(proof.getClaimedRole(), proof.getTimestamp(),
				proof.getSignature(), proof.getRawAuthorPublicKey(), alteredAgreement);
		assertEquals(RoleVerificationStatus.INVALID, proofs.verifyRoleProofStatus(altered, nonce));
		nonce[0] ^= 1;
		assertEquals(RoleVerificationStatus.INVALID, proofs.verifyRoleProofStatus(proof, nonce));
	}

	@Test
	public void testHandshakeDoesNotConsumeFollowingBytes() throws Exception {
		AJN_DiscoveryProtocolHandler handler = new AJN_DiscoveryProtocolHandler(crypto, proofs);
		String message = "DISCOVERY_HELLO_ACK:00000000000000000000000000000000:session\nnext";
		ByteArrayInputStream in = new ByteArrayInputStream(message.getBytes(UTF_8));
		assertTrue(handler.performHandshake(in, new ByteArrayOutputStream(), true));
		assertEquals('n', in.read());
		try {
			handler.getAgreementSession();
			fail("Sessione disponibile prima della prova");
		} catch (IllegalStateException expected) {
			// The handshake alone does not authenticate the remote agreement key.
		}
	}

	private static class RecordingExchange implements ContactExchangeManager {
		private SecretKey masterKey;
		private boolean alice, verified;

		@Override
		public Contact exchangeContacts(DuplexTransportConnection connection,
				SecretKey masterKey, boolean alice, boolean verified) {
			this.masterKey = masterKey;
			this.alice = alice;
			this.verified = verified;
			return getContact();
		}

		@Override
		public Contact exchangeContacts(DuplexTransportConnection connection,
				SecretKey masterKey, boolean alice, boolean verified,
				org.briarproject.bramble.api.crypto.PublicKey expectedAuthorKey) {
			return exchangeContacts(connection, masterKey, alice, verified);
		}

		@Override
		public Contact exchangeContacts(PendingContactId pending,
				DuplexTransportConnection connection, SecretKey masterKey,
				boolean alice, boolean verified) {
			throw new UnsupportedOperationException();
		}
	}
}
