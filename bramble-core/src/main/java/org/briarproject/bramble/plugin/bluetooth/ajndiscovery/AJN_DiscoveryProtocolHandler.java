package org.briarproject.bramble.plugin.bluetooth.ajndiscovery;

import org.briarproject.bramble.api.crypto.CryptoComponent;
import org.briarproject.bramble.api.crypto.KeyPair;
import org.briarproject.bramble.api.crypto.PublicKey;
import org.briarproject.bramble.api.identity.AJN_Role;
import org.briarproject.nullsafety.MethodsNotNullByDefault;
import org.briarproject.nullsafety.ParametersNotNullByDefault;

import java.io.BufferedWriter;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.security.GeneralSecurityException;
import java.util.UUID;
import java.util.logging.Logger;

import javax.annotation.Nullable;
import javax.inject.Inject;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.logging.Level.WARNING;
import static java.util.logging.Logger.getLogger;
import static net.i2p.crypto.eddsa.Utils.bytesToHex;
import static org.briarproject.bramble.api.crypto.CryptoConstants.KEY_TYPE_SIGNATURE;
import static org.briarproject.bramble.plugin.bluetooth.ajndiscovery.AJN_RoleProofManager.RoleProof;
import static org.briarproject.bramble.plugin.bluetooth.ajndiscovery.AJN_RoleProofManager.RoleVerificationStatus;

/**
 * Gestisce l'esecuzione del protocollo applicativo di pre-handshake e richiesta contatto su Socket I/O.
 * Fasi della comunicazione implementate:
 * - FASE 3: Handshake Inizializzazione Sessione (DISCOVERY_HELLO / ACK)
 * - FASE 4: Prova AJN e Autenticazione del Ruolo (AJN_PROOF_AUTH / VERIFY)
 * - FASE 5: Richiesta Contatto e Consenso Utente (CONTACT_REQUEST / RESPONSE)
 * - FASE 6: Handoff al Key Agreement Briar (BRIAR_BAP_INIT)
 */
@MethodsNotNullByDefault
@ParametersNotNullByDefault
public class AJN_DiscoveryProtocolHandler {

	private static final Logger LOG = getLogger(AJN_DiscoveryProtocolHandler.class.getName());
	private static final int PROTOCOL_MESSAGE_MAX_LENGTH = 4096;

	public enum State {
		INIT,
		HELLO_EXCHANGED,
		ROLE_VERIFIED,
		REQUEST_PENDING,
		ACCEPTED,
		REJECTED,
		FAILED
	}

	public interface ProtocolListener {
		void onRoleVerified(AJN_Role remoteRole, byte[] remoteAuthorPublicKey, byte[] remoteAgreementPublicKey, RoleVerificationStatus status);
		void onContactRequestReceived(String alias, String introMessage);
		void onContactResponseReceived(boolean accepted);
		void onError(String message);
	}

	private final AJN_RoleProofManager roleProofManager;
	private final CryptoComponent crypto;
	private final KeyPair localAgreementKeyPair;

	private State currentState = State.INIT;
	private final byte[] localNonce = new byte[16];
	private byte[] remoteNonce = new byte[16];
	private final String sessionId;
	@Nullable
	private AgreementSession agreementSession;
	private boolean initiator;

	/**
	 * Dati d'accordo legati alla prova firmata, non una verifica d'identità
	 * o del consenso dell'utente.
	 */
	public static final class AgreementSession {
		private final KeyPair localKeyPair;
		private final PublicKey remotePublicKey, remoteAuthorPublicKey;
		private final byte[] localNonce, remoteNonce;
		private final boolean initiator;

		AgreementSession(KeyPair localKeyPair, PublicKey remotePublicKey,
				PublicKey remoteAuthorPublicKey,
				byte[] localNonce, byte[] remoteNonce, boolean initiator) {
			this.localKeyPair = localKeyPair;
			this.remotePublicKey = remotePublicKey;
			this.remoteAuthorPublicKey = remoteAuthorPublicKey;
			this.localNonce = localNonce.clone();
			this.remoteNonce = remoteNonce.clone();
			this.initiator = initiator;
		}

		KeyPair getLocalKeyPair() {
			return localKeyPair;
		}

		PublicKey getRemotePublicKey() {
			return remotePublicKey;
		}

		PublicKey getRemoteAuthorPublicKey() {
			return remoteAuthorPublicKey;
		}

		byte[] getLocalNonce() {
			return localNonce.clone();
		}

		byte[] getRemoteNonce() {
			return remoteNonce.clone();
		}

		boolean isInitiator() {
			return initiator;
		}
	}

	@Inject
	public AJN_DiscoveryProtocolHandler(CryptoComponent crypto, AJN_RoleProofManager roleProofManager) {
		this.crypto = crypto;
		this.roleProofManager = roleProofManager;
		this.localAgreementKeyPair = crypto.generateAgreementKeyPair();
		// Genera un nonce casuale di sessione a 16 byte per la prevenzione di Replay Attacks
		crypto.getSecureRandom().nextBytes(localNonce);
		this.sessionId = UUID.randomUUID().toString();
	}

	public State getCurrentState() {
		return currentState;
	}

	public byte[] getLocalNonce() {
		return localNonce.clone();
	}

	public byte[] getRemoteNonce() {
		return remoteNonce.clone();
	}

	/**
	 * Disponibile solo dopo una prova firmata valida; non implica consenso.
	 */
	public AgreementSession getAgreementSession() {
		if (agreementSession == null)
			throw new IllegalStateException("Prova remota non verificata");
		return agreementSession;
	}

	// =========================================================================
	// FASE 3: HANDSHAKE INIZIALE DI SESSIONE (DISCOVERY_HELLO / ACK)
	// =========================================================================

	/**
	 * [FASE 3] Esegue l'Handshake iniziale scambiando i nonce casuali di sessione a 16 byte.
	 *
	 * @param in           InputStream della Socket aperta.
	 * @param out          OutputStream della Socket aperta.
	 * @param isInitiator  true se il nodo locale ha avviato la connessione.
	 * @return true se l'handshake è stato completato con successo.
	 */
	public boolean performHandshake(InputStream in, OutputStream out, boolean isInitiator) throws IOException {
		if (currentState != State.INIT)
			throw new IllegalStateException("Sessione gia' avviata");
		currentState = State.FAILED;
		initiator = isInitiator;

		BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(out, UTF_8));

		if (isInitiator) {
			// 1. Invio DISCOVERY_HELLO
			writer.write("DISCOVERY_HELLO:" + bytesToHex(localNonce) + ":" + sessionId + "\n");
			writer.flush();

			// 2. Attendo DISCOVERY_HELLO_ACK
			String response = readProtocolLine(in);
			if (response != null && response.startsWith("DISCOVERY_HELLO_ACK:")) {
				String[] parts = response.split(":");
				if (parts.length != 3) throw new IOException("ACK discovery non valido");
				this.remoteNonce = hexToBytes(parts[1]);
				if (remoteNonce.length != localNonce.length)
					throw new IOException("Lunghezza nonce remoto non valida");
				this.currentState = State.HELLO_EXCHANGED;
				LOG.info("[FASE 3] Handshake completato con successo (Iniziatore)");
				return true;
			}
		} else {
			// 1. Ricevo DISCOVERY_HELLO
			String line = readProtocolLine(in);
			if (line != null && line.startsWith("DISCOVERY_HELLO:")) {
				String[] parts = line.split(":");
				if (parts.length != 3) throw new IOException("Hello discovery non valido");
				this.remoteNonce = hexToBytes(parts[1]);
				if (remoteNonce.length != localNonce.length)
					throw new IOException("Lunghezza nonce remoto non valida");

				// 2. Rispondo con DISCOVERY_HELLO_ACK
				writer.write("DISCOVERY_HELLO_ACK:" + bytesToHex(localNonce) + ":" + sessionId + "\n");
				writer.flush();
				this.currentState = State.HELLO_EXCHANGED;
				LOG.info("[FASE 3] Handshake completato con successo (Ricevente)");
				return true;
			}
		}

		this.currentState = State.FAILED;
		return false;
	}

	// =========================================================================
	// FASE 4: PROVA AJN & AUTENTICAZIONE DEL RUOLO (AJN_PROOF_AUTH)
	// =========================================================================

	/**
	 * [FASE 4] Esegue lo scambio e la verifica della prova di ruolo AJN (SANDBOX / TRUSTED).
	 *
	 * @param in                    InputStream della Socket.
	 * @param out                   OutputStream della Socket.
	 * @param localRole             Ruolo AJN del nodo locale.
	 * @param localSignatureKeyPair Coppia di chiavi di firma Ed25519 dell'autore locale.
	 * @param listener              Callback di notifica dell'esito.
	 * @return true se la firma ed il nonce del nodo remoto sono stati verificati con successo.
	 */
	public boolean exchangeAndVerifyRoleProof(
			InputStream in,
			OutputStream out,
			AJN_Role localRole,
			KeyPair localSignatureKeyPair,
			ProtocolListener listener) throws IOException {

		if (currentState != State.HELLO_EXCHANGED) {
			LOG.warning("[FASE 4] Impossibile scambiare la prova di ruolo: stato non valido (" + currentState + ")");
			return false;
		}
		if (!KEY_TYPE_SIGNATURE.equals(localSignatureKeyPair.getPrivate().getKeyType()))
			throw new IllegalArgumentException("La chiave dell'autore deve essere Ed25519");
		currentState = State.FAILED;

		BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(out, UTF_8));

		try {
			// 1. Estraggo la chiave pubblica di firma Ed25519 e la chiave d'accordo Curve25519
			byte[] rawAuthorPubKey = localSignatureKeyPair.getPublic().getEncoded();
			byte[] rawAgreementPubKey = localAgreementKeyPair.getPublic().getEncoded();

			// 2. Genero la mia prova AJN firmata ed25519 usando il nonce remoto ed inclusiva della chiave d'accordo
			RoleProof myProof = roleProofManager.createRoleProof(
					localRole,
					remoteNonce,
					localSignatureKeyPair.getPrivate(),
					rawAuthorPubKey,
					rawAgreementPubKey
			);

			// 3. Trasmetto la mia prova AJN sul canale
			writer.write("AJN_PROOF_AUTH:" + myProof.getClaimedRole().name() + ":" + myProof.getTimestamp() + ":"
					+ bytesToHex(myProof.getRawAuthorPublicKey()) + ":"
					+ bytesToHex(myProof.getRawAgreementPublicKey()) + ":"
					+ bytesToHex(myProof.getSignature()) + "\n");
			writer.flush();

			// 4. Ricevo ed esamino la prova AJN trasmessa dal nodo remoto
			String response = readProtocolLine(in);
			if (response != null && response.startsWith("AJN_PROOF_AUTH:")) {
				String[] parts = response.split(":");
				if (parts.length != 6) throw new IOException("Prova AJN non valida");
				AJN_Role remoteRole;
				long remoteTimestamp;
				try {
					remoteRole = AJN_Role.valueOf(parts[1]);
					remoteTimestamp = Long.parseLong(parts[2]);
				} catch (IllegalArgumentException e) {
					throw new IOException("Prova AJN non valida", e);
				}
				byte[] remoteAuthorPubKey = hexToBytes(parts[3]);
				byte[] remoteAgreementPubKey = hexToBytes(parts[4]);
				byte[] remoteSignature = hexToBytes(parts[5]);

				RoleProof remoteProof = new RoleProof(
						remoteRole,
						remoteTimestamp,
						remoteSignature,
						remoteAuthorPubKey,
						remoteAgreementPubKey
				);

				// 5. Verifico l'autenticità dell'origine ed il legato crittografico con la chiave ECDH
				RoleVerificationStatus status = roleProofManager.verifyRoleProofStatus(remoteProof, localNonce);
				if (status != RoleVerificationStatus.INVALID) {
					PublicKey remoteAgreementKey = crypto.getAgreementKeyParser()
							.parsePublicKey(remoteAgreementPubKey.clone());
					PublicKey remoteAuthorKey = crypto.getSignatureKeyParser()
							.parsePublicKey(remoteAuthorPubKey.clone());
					agreementSession = new AgreementSession(localAgreementKeyPair,
							remoteAgreementKey, remoteAuthorKey, localNonce,
							remoteNonce, initiator);
					this.currentState = State.ROLE_VERIFIED;
					listener.onRoleVerified(remoteRole, remoteAuthorPubKey, remoteAgreementPubKey, status);
					LOG.info("[FASE 4] Prova dell'origine e chiavi verificate. Ruolo autodichiarato: " + remoteRole + " (Status: " + status + ")");
					return true;
				} else {
					LOG.warning("[FASE 4] Verifica della firma della prova AJN fallita per il nodo remoto");
				}
			}
		} catch (GeneralSecurityException e) {
			LOG.log(WARNING, "[FASE 4] Errore crittografico durante l'attestazione AJN", e);
		}

		this.currentState = State.FAILED;
		listener.onError("Verifica prova AJN fallita");
		return false;
	}

	// =========================================================================
	// FASE 5: RICHIESTA E DECISIONE DEL CONTATTO (CONTACT_REQUEST / RESPONSE)
	// =========================================================================

	/**
	 * [FASE 5] Invia la richiesta di contatto dal nodo richiedente al nodo destinatario.
	 */
	public void sendContactRequest(OutputStream out, String alias, String message) throws IOException {
		if (alias.indexOf(':') >= 0 || alias.indexOf('\n') >= 0 ||
				alias.indexOf('\r') >= 0 || message.indexOf('\n') >= 0 ||
				message.indexOf('\r') >= 0)
			throw new IOException("Richiesta di contatto non valida");
		BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(out, UTF_8));
		writer.write("CONTACT_REQUEST:" + alias + ":" + message + "\n");
		writer.flush();
		this.currentState = State.REQUEST_PENDING;
		LOG.info("[FASE 5] Inviata richiesta di contatto a " + alias);
	}

	/**
	 * Riceve una richiesta solo dopo aver verificato la prova firmata del peer.
	 */
	public void receiveContactRequest(InputStream in, ProtocolListener listener)
			throws IOException {
		if (currentState != State.ROLE_VERIFIED)
			throw new IllegalStateException("Prova remota non verificata");
		String line = readProtocolLine(in);
		if (line == null || !line.startsWith("CONTACT_REQUEST:"))
			throw new IOException("Richiesta di contatto non valida");
		String[] parts = line.split(":", 3);
		if (parts.length != 3 || parts[1].isEmpty())
			throw new IOException("Richiesta di contatto non valida");
		currentState = State.REQUEST_PENDING;
		listener.onContactRequestReceived(parts[1], parts[2]);
	}

	/**
	 * Riceve e restituisce la decisione relativa alla richiesta inviata.
	 */
	public boolean receiveContactResponse(InputStream in, ProtocolListener listener)
			throws IOException {
		if (currentState != State.REQUEST_PENDING)
			throw new IllegalStateException("Richiesta non pendente");
		String line = readProtocolLine(in);
		boolean accepted;
		if ("CONTACT_RESPONSE:ACCEPTED".equals(line)) accepted = true;
		else if ("CONTACT_RESPONSE:REJECTED".equals(line)) accepted = false;
		else throw new IOException("Risposta di contatto non valida");
		currentState = accepted ? State.ACCEPTED : State.REJECTED;
		listener.onContactResponseReceived(accepted);
		return accepted;
	}

	/**
	 * [FASE 5] Invia l'esito della decisione dell'utente destinatario (Accetta / Rifiuta).
	 */
	public void sendContactResponse(OutputStream out, boolean accepted) throws IOException {
		BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(out, UTF_8));
		writer.write("CONTACT_RESPONSE:" + (accepted ? "ACCEPTED" : "REJECTED") + "\n");
		writer.flush();
		this.currentState = accepted ? State.ACCEPTED : State.REJECTED;
		LOG.info("[FASE 5] Inviata risposta richiesta contatto: " + (accepted ? "ACCEPTED" : "REJECTED"));
	}

	/**
	 * [FASE 6] Trasmette il payload di commitment BAP per cedere lo socket a KeyAgreementProtocol.
	 */
	public void sendBriarBapInit(OutputStream out, String bapCommitment) throws IOException {
		BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(out, UTF_8));
		writer.write("BRIAR_BAP_INIT:" + bapCommitment + "\n");
		writer.flush();
		LOG.info("[FASE 6] Trasmesso payload BAP per l'avvio del Key Agreement nativo Briar");
	}

	/** Lo stream resta al chiamante e non viene bufferizzato dal protocollo. */
	public void closeTextReader() throws IOException {
	}

	@Nullable
	private static String readProtocolLine(InputStream in) throws IOException {
		ByteArrayOutputStream line = new ByteArrayOutputStream();
		int b;
		while ((b = in.read()) != -1) {
			if (b == '\n') {
				byte[] bytes = line.toByteArray();
				int length = bytes.length;
				if (length > 0 && bytes[length - 1] == '\r') length--;
				return new String(bytes, 0, length, UTF_8);
			}
			if (line.size() >= PROTOCOL_MESSAGE_MAX_LENGTH)
				throw new IOException("Messaggio discovery troppo lungo");
			line.write(b);
		}
		if (line.size() == 0) return null;
		throw new IOException("Messaggio discovery incompleto");
	}

	private static byte[] hexToBytes(String hex) throws IOException {
		int len = hex.length();
		if (len % 2 != 0) throw new IOException("Esadecimale non valido");
		byte[] data = new byte[len / 2];
		for (int i = 0; i < len; i += 2) {
			int high = Character.digit(hex.charAt(i), 16);
			int low = Character.digit(hex.charAt(i + 1), 16);
			if (high < 0 || low < 0)
				throw new IOException("Esadecimale non valido");
			data[i / 2] = (byte) ((high << 4) + low);
		}
		return data;
	}
}
