package org.briarproject.bramble.plugin.bluetooth.ajndiscovery;

import org.briarproject.bramble.api.crypto.CryptoComponent;
import org.briarproject.bramble.api.crypto.PrivateKey;
import org.briarproject.bramble.api.crypto.PublicKey;
import org.briarproject.bramble.api.identity.AJN_Role;
import org.briarproject.bramble.api.system.Clock;
import org.briarproject.nullsafety.MethodsNotNullByDefault;
import org.briarproject.nullsafety.ParametersNotNullByDefault;

import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

import javax.inject.Inject;
import javax.inject.Singleton;

import static java.util.logging.Level.WARNING;
import static java.util.logging.Logger.getLogger;

/**
 * Gestisce la creazione e la verifica delle attestazioni di appartenenza e ruolo alla rete AJN.
 * <p>
 * Distingue esplicitamente tra **Ruolo Auto-Dichiarato (Claimed Role)** e **Ruolo Verificato dalla Comunità**,
 * evitando che un ruolo autodichiarato non ancora attestato venga usato per autorizzazioni privilegiate.
 */
@Singleton
@MethodsNotNullByDefault
@ParametersNotNullByDefault
public class AJN_RoleProofManager {

	private static final Logger LOG = getLogger(AJN_RoleProofManager.class.getName());

	private static final String PROOF_LABEL = "org.briarproject.ajn.ROLE_PROOF_SIGNATURE";
	private static final long MAX_CLOCK_SKEW_MS = TimeUnit.MINUTES.toMillis(10);

	/**
	 * Stato di verifica del ruolo a seguito del controllo crittografico.
	 */
	public enum RoleVerificationStatus {
		/** Firma Ed25519 e nonce validi, ma il ruolo è autodichiarato dal nodo (non ancora attestato dalla rete). */
		CLAIMED_UNVERIFIED,

		/** Firma valida e ruolo confermato da credenziale/DB comunitario. */
		VERIFIED_BY_COMMUNITY,

		/** Firma o nonce non validi, oppure timestamp scaduto (replay attack). */
		INVALID
	}

	/**
	 * Classe per formattare la prova di ruolo e le chiavi scambiate tra i nodi.
	 */
	public static class RoleProof {
		private final AJN_Role claimedRole;
		private final long timestamp;
		private final byte[] signature;
		private final byte[] rawAuthorPublicKey;    // Chiave di Firma Ed25519
		private final byte[] rawAgreementPublicKey; // Chiave d'Accordo Curve25519

		public RoleProof(
				AJN_Role claimedRole,
				long timestamp,
				byte[] signature,
				byte[] rawAuthorPublicKey,
				byte[] rawAgreementPublicKey) {
			this.claimedRole = claimedRole;
			this.timestamp = timestamp;
			this.signature = signature;
			this.rawAuthorPublicKey = rawAuthorPublicKey;
			this.rawAgreementPublicKey = rawAgreementPublicKey;
		}

		public AJN_Role getClaimedRole() {
			return claimedRole;
		}

		public long getTimestamp() {
			return timestamp;
		}

		public byte[] getSignature() {
			return signature;
		}

		public byte[] getRawAuthorPublicKey() {
			return rawAuthorPublicKey;
		}

		public byte[] getRawAgreementPublicKey() {
			return rawAgreementPublicKey;
		}
	}

	private final CryptoComponent crypto;
	private final Clock clock;

	@Inject
	public AJN_RoleProofManager(CryptoComponent crypto, Clock clock) {
		this.crypto = crypto;
		this.clock = clock;
	}

	/**
	 * Crea un'attestazione di ruolo firmata digitalmente con la chiave d'identità di firma (Ed25519).
	 * Firma anche la chiave pubblica d'accordo (Curve25519) per legarla crittograficamente all'identità.
	 *
	 * @param role                   Il ruolo autodichiarato dal nodo (SANDBOX o TRUSTED).
	 * @param sessionNonce           Il nonce inviato dall'altro dispositivo per prevenire replay attacks.
	 * @param signaturePrivateKey    La chiave privata di firma Ed25519 dell'autore locale.
	 * @param rawAuthorPublicKey     I byte della chiave pubblica di firma Ed25519.
	 * @param rawAgreementPublicKey  I byte della chiave pubblica d'accordo Curve25519 per l'ECDH.
	 * @return Oggetto RoleProof contenente il ruolo dichiarato, il timestamp, la firma e le chiavi.
	 */
	public RoleProof createRoleProof(
			AJN_Role role,
			byte[] sessionNonce,
			PrivateKey signaturePrivateKey,
			byte[] rawAuthorPublicKey,
			byte[] rawAgreementPublicKey) throws GeneralSecurityException {

		long now = clock.currentTimeMillis();
		byte[] toSign = buildSignedPayload(role, sessionNonce, now, rawAgreementPublicKey);
		byte[] signature = crypto.sign(PROOF_LABEL, toSign, signaturePrivateKey);

		return new RoleProof(role, now, signature, rawAuthorPublicKey, rawAgreementPublicKey);
	}

	/**
	 * Verifica l'autenticità dell'origine e l'integrità della dichiarazione di ruolo ricevuta dal nodo remoto.
	 *
	 * @param proof         La prova di ruolo ricevuta dal nodo remoto.
	 * @param expectedNonce Il nonce di sessione che abbiamo inviato al nodo remoto.
	 * @return Stato di verifica: CLAIMED_UNVERIFIED se la firma è valida, INVALID altrimenti.
	 */
	public RoleVerificationStatus verifyRoleProofStatus(RoleProof proof, byte[] expectedNonce) {
		long now = clock.currentTimeMillis();

		// 1. Controllo Replay Attack: Verifico il timestamp del mittente (tolleranza 10 min)
		if (Math.abs(now - proof.getTimestamp()) > MAX_CLOCK_SKEW_MS) {
			LOG.warning("Prova AJN rifiutata: timestamp scaduto o non valido. Delta: " + (now - proof.getTimestamp()) + " ms");
			return RoleVerificationStatus.INVALID;
		}

		try {
			// 2. Ricostruisco il payload originale sottoscritto
			byte[] expectedSignedPayload = buildSignedPayload(
					proof.getClaimedRole(),
					expectedNonce,
					proof.getTimestamp(),
					proof.getRawAgreementPublicKey()
			);

			// 3. Estraggo la chiave pubblica di firma Ed25519 dal parser di Briar
			PublicKey authorPublicKey = crypto.getSignatureKeyParser().parsePublicKey(proof.getRawAuthorPublicKey());

			// 4. Verifico anche che la chiave d'accordo Curve25519 sia sintatticamente valida
			crypto.getAgreementKeyParser().parsePublicKey(proof.getRawAgreementPublicKey());

			// 5. Verifico la firma crittografica Ed25519 dell'autore
			boolean isValidSignature = crypto.verifySignature(
					proof.getSignature(),
					PROOF_LABEL,
					expectedSignedPayload,
					authorPublicKey
			);

			if (isValidSignature) {
				// La firma garantisce il possesso della chiave privata ed il legato con la chiave ECDH.
				// Il ruolo è trattato come autodichiarato (CLAIMED_UNVERIFIED) fino a verifica con DB/Comunità.
				return RoleVerificationStatus.CLAIMED_UNVERIFIED;
			} else {
				return RoleVerificationStatus.INVALID;
			}

		} catch (GeneralSecurityException e) {
			LOG.log(WARNING, "Errore durante la verifica della firma della prova AJN", e);
			return RoleVerificationStatus.INVALID;
		}
	}

	/**
	 * Mantiene retrocompatibilità per boolean check.
	 */
	public boolean verifyRoleProof(RoleProof proof, byte[] expectedNonce) {
		return verifyRoleProofStatus(proof, expectedNonce) != RoleVerificationStatus.INVALID;
	}

	private byte[] buildSignedPayload(AJN_Role role, byte[] sessionNonce, long timestamp, byte[] rawAgreementPublicKey) {
		byte[] roleBytes = role.name().getBytes();
		ByteBuffer buffer = ByteBuffer.allocate(sessionNonce.length + roleBytes.length + 8 + rawAgreementPublicKey.length);
		buffer.put(sessionNonce);
		buffer.put(roleBytes);
		buffer.putLong(timestamp);
		buffer.put(rawAgreementPublicKey);
		return buffer.array();
	}
}
