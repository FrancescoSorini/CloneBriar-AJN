package org.briarproject.bramble.plugin.bluetooth.ajndiscovery;

import org.briarproject.bramble.api.crypto.CryptoComponent;
import org.briarproject.bramble.api.crypto.KeyPair;
import org.briarproject.bramble.api.identity.AJN_Role;
import org.briarproject.nullsafety.MethodsNotNullByDefault;
import org.briarproject.nullsafety.ParametersNotNullByDefault;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.security.GeneralSecurityException;
import java.util.UUID;
import java.util.logging.Logger;

import javax.inject.Inject;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.logging.Level.WARNING;
import static java.util.logging.Logger.getLogger;
import static org.briarproject.bramble.plugin.bluetooth.ajndiscovery.AJN_RoleProofManager.RoleProof;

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
		void onRoleVerified(AJN_Role remoteRole, byte[] remotePublicKey);
		void onContactRequestReceived(String alias, String introMessage);
		void onContactResponseReceived(boolean accepted);
		void onError(String message);
	}

	private final AJN_RoleProofManager roleProofManager;

	private State currentState = State.INIT;
	private final byte[] localNonce = new byte[16];
	private byte[] remoteNonce = new byte[16];
	private final String sessionId;

	@Inject
	public AJN_DiscoveryProtocolHandler(CryptoComponent crypto, AJN_RoleProofManager roleProofManager) {
		this.roleProofManager = roleProofManager;
		// Genera un nonce casuale di sessione a 16 byte per la prevenzione di Replay Attacks
		crypto.getSecureRandom().nextBytes(localNonce);
		this.sessionId = UUID.randomUUID().toString();
	}

	public State getCurrentState() {
		return currentState;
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
		BufferedReader reader = new BufferedReader(new InputStreamReader(in, UTF_8));
		BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(out, UTF_8));

		if (isInitiator) {
			// 1. Invio DISCOVERY_HELLO
			writer.write("DISCOVERY_HELLO:" + bytesToHex(localNonce) + ":" + sessionId + "\n");
			writer.flush();

			// 2. Attendo DISCOVERY_HELLO_ACK
			String response = reader.readLine();
			if (response != null && response.startsWith("DISCOVERY_HELLO_ACK:")) {
				String[] parts = response.split(":");
				this.remoteNonce = hexToBytes(parts[1]);
				this.currentState = State.HELLO_EXCHANGED;
				LOG.info("[FASE 3] Handshake completato con successo (Iniziatore)");
				return true;
			}
		} else {
			// 1. Ricevo DISCOVERY_HELLO
			String line = reader.readLine();
			if (line != null && line.startsWith("DISCOVERY_HELLO:")) {
				String[] parts = line.split(":");
				this.remoteNonce = hexToBytes(parts[1]);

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
	 * @param in            InputStream della Socket.
	 * @param out           OutputStream della Socket.
	 * @param localRole     Ruolo AJN del nodo locale.
	 * @param localKeyPair  Coppia di chiavi d'identità del nodo locale.
	 * @param listener      Callback di notifica dell'esito.
	 * @return true se il ruolo del nodo remoto è stato verificato con successo.
	 */
	public boolean exchangeAndVerifyRoleProof(InputStream in, OutputStream out, AJN_Role localRole,
			KeyPair localKeyPair, ProtocolListener listener) throws IOException {

		if (currentState != State.HELLO_EXCHANGED) {
			LOG.warning("[FASE 4] Impossibile scambiare la prova di ruolo: stato non valido (" + currentState + ")");
			return false;
		}

		BufferedReader reader = new BufferedReader(new InputStreamReader(in, UTF_8));
		BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(out, UTF_8));

		try {
			// 1. Genero la mia prova AJN firmata ed25519 usando il nonce remoto ricevuto
			byte[] rawPubKey = localKeyPair.getPublic().getEncoded();
			RoleProof myProof = roleProofManager.createRoleProof(localRole, remoteNonce, localKeyPair.getPrivate(), rawPubKey);

			// 2. Trasmetto la mia prova AJN sul canale
			writer.write("AJN_PROOF_AUTH:" + myProof.getRole().name() + ":" + myProof.getTimestamp() + ":"
					+ bytesToHex(myProof.getRawPublicKey()) + ":" + bytesToHex(myProof.getSignature()) + "\n");
			writer.flush();

			// 3. Ricevo ed esamino la prova AJN trasmessa dal nodo remoto
			String response = reader.readLine();
			if (response != null && response.startsWith("AJN_PROOF_AUTH:")) {
				String[] parts = response.split(":");
				AJN_Role remoteRole = AJN_Role.valueOf(parts[1]);
				long remoteTimestamp = Long.parseLong(parts[2]);
				byte[] remotePubKey = hexToBytes(parts[3]);
				byte[] remoteSignature = hexToBytes(parts[4]);

				RoleProof remoteProof = new RoleProof(remoteRole, remoteTimestamp, remoteSignature, remotePubKey);

				// 4. Verifico la prova crittografica del nodo remoto usando il mio nonce locale
				boolean isValid = roleProofManager.verifyRoleProof(remoteProof, localNonce);
				if (isValid) {
					this.currentState = State.ROLE_VERIFIED;
					listener.onRoleVerified(remoteRole, remotePubKey);
					LOG.info("[FASE 4] Ruolo del nodo remoto verificato con successo: " + remoteRole);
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
		BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(out, UTF_8));
		writer.write("CONTACT_REQUEST:" + alias + ":" + message + "\n");
		writer.flush();
		this.currentState = State.REQUEST_PENDING;
		LOG.info("[FASE 5] Inviata richiesta di contatto a " + alias);

		//bisognerà usare line.split(":", 3)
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

	// =========================================================================
	// FASE 6: HAND-OFF AL KEY AGREEMENT BRIAR (BRIAR_BAP_INIT)
	// =========================================================================

	/**
	 * [FASE 6] Trasmette il payload di commitment BAP per cedere lo socket a KeyAgreementProtocol.
	 */
	public void sendBriarBapInit(OutputStream out, String bapCommitment) throws IOException {
		BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(out, UTF_8));
		writer.write("BRIAR_BAP_INIT:" + bapCommitment + "\n");
		writer.flush();
		LOG.info("[FASE 6] Trasmesso payload BAP per l'avvio del Key Agreement nativo Briar");
	}

	private static String bytesToHex(byte[] bytes) {
		StringBuilder sb = new StringBuilder();
		for (byte b : bytes) sb.append(String.format("%02x", b));
		return sb.toString();
	}

	private static byte[] hexToBytes(String hex) {
		int len = hex.length();
		byte[] data = new byte[len / 2];
		for (int i = 0; i < len; i += 2) {
			data[i / 2] = (byte) ((Character.digit(hex.charAt(i), 16) << 4)
					+ Character.digit(hex.charAt(i + 1), 16));
		}
		return data;
	}
}
