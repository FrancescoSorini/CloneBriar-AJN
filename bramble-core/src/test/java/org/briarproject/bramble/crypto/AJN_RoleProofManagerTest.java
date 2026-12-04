package org.briarproject.bramble.crypto;

import org.briarproject.bramble.api.crypto.CryptoComponent;
import org.briarproject.bramble.api.crypto.KeyPair;
import org.briarproject.bramble.api.identity.AJN_Role;
import org.briarproject.bramble.api.system.Clock;
import org.briarproject.bramble.plugin.bluetooth.ajndiscovery.AJN_RoleProofManager;
import org.briarproject.bramble.plugin.bluetooth.ajndiscovery.AJN_RoleProofManager.RoleProof;
import org.briarproject.bramble.test.BrambleTestCase;
import org.briarproject.bramble.test.TestSecureRandomProvider;
import org.junit.Test;

import static org.briarproject.bramble.plugin.bluetooth.ajndiscovery.AJN_RoleProofManager.RoleVerificationStatus.CLAIMED_UNVERIFIED;
import static org.briarproject.bramble.plugin.bluetooth.ajndiscovery.AJN_RoleProofManager.RoleVerificationStatus.INVALID;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class AJN_RoleProofManagerTest extends BrambleTestCase {

	private static final long SKEW = 600_000L;
	private final CryptoComponent crypto =
			new CryptoComponentImpl(new TestSecureRandomProvider(), null);
	private final MutableClock clock = new MutableClock();
	private final AJN_RoleProofManager manager =
			new AJN_RoleProofManager(crypto, clock);
	private final KeyPair signature = crypto.generateSignatureKeyPair();
	private final KeyPair agreement = crypto.generateAgreementKeyPair();
	private final byte[] nonce = new byte[16];

	private RoleProof createProof() throws Exception {
		return manager.createRoleProof(AJN_Role.TRUSTED, nonce,
				signature.getPrivate(), signature.getPublic().getEncoded(),
				agreement.getPublic().getEncoded());
	}

	// Verifica che una firma valida produca solo un ruolo autodichiarato.
	@Test
	public void testValidProofIsNotCommunityVerified() throws Exception {
		RoleProof proof = createProof();
		assertEquals(CLAIMED_UNVERIFIED, manager.verifyRoleProofStatus(proof, nonce));
		assertTrue(manager.verifyRoleProof(proof, nonce));
	}

	// Verifica la tolleranza temporale sui due estremi inclusi.
	@Test
	public void testTimestampWindow() throws Exception {
		clock.now = 2 * SKEW;
		RoleProof proof = createProof();
		for (long delta : new long[] {-SKEW - 1, -SKEW, 0, SKEW, SKEW + 1}) {
			clock.now = proof.getTimestamp() + delta;
			assertEquals(Math.abs(delta) <= SKEW ? CLAIMED_UNVERIFIED : INVALID,
					manager.verifyRoleProofStatus(proof, nonce));
		}
	}

	// Verifica che nonce, ruolo e chiave di accordo siano legati alla firma.
	@Test
	public void testRejectsTamperedSignedData() throws Exception {
		RoleProof proof = createProof();
		byte[] otherNonce = nonce.clone();
		otherNonce[0] = 1;
		assertEquals(INVALID, manager.verifyRoleProofStatus(proof, otherNonce));
		RoleProof changedRole = new RoleProof(AJN_Role.SANDBOX,
				proof.getTimestamp(), proof.getSignature(),
				proof.getRawAuthorPublicKey(), proof.getRawAgreementPublicKey());
		assertEquals(INVALID, manager.verifyRoleProofStatus(changedRole, nonce));
		RoleProof changedKey = new RoleProof(proof.getClaimedRole(),
				proof.getTimestamp(), proof.getSignature(),
				proof.getRawAuthorPublicKey(),
				crypto.generateAgreementKeyPair().getPublic().getEncoded());
		assertEquals(INVALID, manager.verifyRoleProofStatus(changedKey, nonce));
		assertFalse(manager.verifyRoleProof(changedKey, nonce));
	}

	// Verifica il rifiuto di chiavi pubbliche malformate e firme alterate.
	@Test
	public void testRejectsMalformedKeysAndSignature() throws Exception {
		RoleProof proof = createProof();
		RoleProof badAuthor = new RoleProof(proof.getClaimedRole(),
				proof.getTimestamp(), proof.getSignature(), new byte[1],
				proof.getRawAgreementPublicKey());
		assertEquals(INVALID, manager.verifyRoleProofStatus(badAuthor, nonce));
		RoleProof badAgreement = new RoleProof(proof.getClaimedRole(),
				proof.getTimestamp(), proof.getSignature(),
				proof.getRawAuthorPublicKey(), new byte[1]);
		assertEquals(INVALID, manager.verifyRoleProofStatus(badAgreement, nonce));
		byte[] signatureBytes = proof.getSignature().clone();
		signatureBytes[0] ^= 1;
		RoleProof badSignature = new RoleProof(proof.getClaimedRole(),
				proof.getTimestamp(), signatureBytes, proof.getRawAuthorPublicKey(),
				proof.getRawAgreementPublicKey());
		assertEquals(INVALID, manager.verifyRoleProofStatus(badSignature, nonce));
	}

	private static class MutableClock implements Clock {
		private long now;

		@Override
		public long currentTimeMillis() {
			return now;
		}

		@Override
		public void sleep(long milliseconds) {
			now += milliseconds;
		}
	}
}
