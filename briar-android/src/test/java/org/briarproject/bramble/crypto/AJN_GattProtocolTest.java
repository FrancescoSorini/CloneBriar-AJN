package org.briarproject.bramble.crypto;

import org.briarproject.bramble.api.contact.ContactExchangeManager;
import org.briarproject.bramble.api.crypto.CryptoComponent;
import org.briarproject.bramble.api.crypto.KeyPair;
import org.briarproject.bramble.api.crypto.SecretKey;
import org.briarproject.bramble.api.identity.AJN_Role;
import org.briarproject.bramble.api.plugin.duplex.DuplexTransportConnection;
import org.briarproject.bramble.plugin.bluetooth.ajndiscovery.AJN_DiscoveryProtocolHandler;
import org.briarproject.bramble.plugin.bluetooth.ajndiscovery.AJN_GattStream;
import org.briarproject.bramble.plugin.bluetooth.ajndiscovery.AJN_KeyAgreementBridge;
import org.briarproject.bramble.plugin.bluetooth.ajndiscovery.AJN_RoleProofManager;
import org.briarproject.bramble.system.SystemClock;
import org.briarproject.bramble.test.TestSecureRandomProvider;
import org.junit.Test;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.briarproject.bramble.plugin.bluetooth.ajndiscovery.AJN_RoleProofManager.RoleVerificationStatus.CLAIMED_UNVERIFIED;
import static org.briarproject.bramble.test.TestUtils.getContact;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class AJN_GattProtocolTest {

	@Test
	public void exchangesRequestAndContactDataOverGattStream() throws Exception {
		CryptoComponent crypto = new CryptoComponentImpl(new TestSecureRandomProvider(), null);
		AJN_RoleProofManager proofs = new AJN_RoleProofManager(crypto, new SystemClock());
		AJN_DiscoveryProtocolHandler alice = new AJN_DiscoveryProtocolHandler(crypto, proofs);
		AJN_DiscoveryProtocolHandler bob = new AJN_DiscoveryProtocolHandler(crypto, proofs);
		KeyPair aliceKey = crypto.generateSignatureKeyPair();
		KeyPair bobKey = crypto.generateSignatureKeyPair();
		AtomicReference<AJN_GattStream> a = new AtomicReference<>();
		AtomicReference<AJN_GattStream> b = new AtomicReference<>();
		a.set(new AJN_GattStream(packet -> b.get().receive(packet)));
		b.set(new AJN_GattStream(packet -> a.get().receive(packet)));
		ContactExchangeManager exchange = mock(ContactExchangeManager.class);
		AtomicReference<SecretKey> aliceSecret = new AtomicReference<>();
		AtomicReference<SecretKey> bobSecret = new AtomicReference<>();
		when(exchange.exchangeContacts(any(DuplexTransportConnection.class),
				any(SecretKey.class), anyBoolean(), eq(false), any()))
				.thenAnswer(invocation -> {
					DuplexTransportConnection conn = invocation.getArgument(0);
					SecretKey secret = invocation.getArgument(1);
					boolean initiator = invocation.getArgument(2);
					assertFalse((boolean) invocation.getArgument(3));
					if (initiator) {
						aliceSecret.set(secret);
						conn.getWriter().getOutputStream().write(41);
						assertEquals(42, conn.getReader().getInputStream().read());
					} else {
						bobSecret.set(secret);
						assertEquals(41, conn.getReader().getInputStream().read());
						conn.getWriter().getOutputStream().write(42);
					}
					return getContact();
				});
		AJN_KeyAgreementBridge bridge = new AJN_KeyAgreementBridge(crypto, exchange);
		ExecutorService executor = Executors.newFixedThreadPool(2);
		try {
			Future<?> first = executor.submit(() -> {
				assertTrue(alice.performHandshake(a.get().getInputStream(),
						a.get().getOutputStream(), true));
				assertTrue(alice.exchangeAndVerifyRoleProof(a.get().getInputStream(),
						a.get().getOutputStream(), AJN_Role.SANDBOX, aliceKey,
						new Listener()));
				alice.sendContactRequest(a.get().getOutputStream(), "Alice", "Hello");
				assertTrue(alice.receiveContactResponse(a.get().getInputStream(), new Listener()));
				bridge.performContactExchange(a.get().getInputStream(), a.get().getOutputStream(),
						alice.getAgreementSession());
				a.get().finish();
				return null;
			});
			Future<?> second = executor.submit(() -> {
				assertTrue(bob.performHandshake(b.get().getInputStream(),
						b.get().getOutputStream(), false));
				assertTrue(bob.exchangeAndVerifyRoleProof(b.get().getInputStream(),
						b.get().getOutputStream(), AJN_Role.SANDBOX, bobKey, new Listener()));
				bob.receiveContactRequest(b.get().getInputStream(), new Listener());
				bob.sendContactResponse(b.get().getOutputStream(), true);
				bridge.performContactExchange(b.get().getInputStream(), b.get().getOutputStream(),
						bob.getAgreementSession());
				b.get().finish();
				return null;
			});
			first.get(20, TimeUnit.SECONDS);
			second.get(20, TimeUnit.SECONDS);
			assertArrayEquals(aliceSecret.get().getBytes(), bobSecret.get().getBytes());
		} finally {
			a.get().close();
			b.get().close();
			executor.shutdownNow();
		}
	}

	private static class Listener implements AJN_DiscoveryProtocolHandler.ProtocolListener {
		@Override
		public void onRoleVerified(AJN_Role role, byte[] author, byte[] agreement,
				AJN_RoleProofManager.RoleVerificationStatus status) {
			assertEquals(CLAIMED_UNVERIFIED, status);
		}

		@Override
		public void onContactRequestReceived(String alias, String message) {
			assertEquals("Alice", alias);
			assertEquals("Hello", message);
		}

		@Override
		public void onContactResponseReceived(boolean accepted) {
			assertTrue(accepted);
		}

		@Override
		public void onError(String message) {
			fail(message);
		}
	}
}
