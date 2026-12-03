package org.briarproject.bramble.plugin.bluetooth.ajndiscovery;

import org.briarproject.bramble.api.contact.Contact;
import org.briarproject.bramble.api.contact.ContactExchangeManager;
import org.briarproject.bramble.api.contact.event.ContactAddedEvent;
import org.briarproject.bramble.api.crypto.CryptoComponent;
import org.briarproject.bramble.api.crypto.KeyPair;
import org.briarproject.bramble.api.crypto.PublicKey;
import org.briarproject.bramble.api.crypto.SecretKey;
import org.briarproject.bramble.api.db.DbException;
import org.briarproject.bramble.api.event.EventBus;
import org.briarproject.bramble.api.plugin.TransportConnectionReader;
import org.briarproject.bramble.api.plugin.TransportConnectionWriter;
import org.briarproject.bramble.api.plugin.duplex.DuplexTransportConnection;
import org.briarproject.bramble.api.properties.TransportProperties;
import org.briarproject.nullsafety.MethodsNotNullByDefault;
import org.briarproject.nullsafety.ParametersNotNullByDefault;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.GeneralSecurityException;
import java.util.logging.Logger;

import javax.inject.Inject;
import javax.inject.Singleton;

import static java.util.logging.Level.WARNING;
import static java.util.logging.Logger.getLogger;

/**
 * Ponte tra la nuova scoperta automatizzata AJN e il motore di Key Agreement & Contact Exchange di Briar.
 * <p>
 * Questo ponte riceve lo stream I/O della socket aperta (Bluetooth RFCOMM o Wi-Fi Direct TCP) a seguito
 * dell'accettazione dell'utente (Fase 5) e incapsula i dati direttamente in {@link ContactExchangeManager},
 * aggiungendo il nuovo contatto nel database cifrato di Briar senza richiedere la scansione del QR Code.
 */
@Singleton
@MethodsNotNullByDefault
@ParametersNotNullByDefault
public class AJN_KeyAgreementBridge {

	private static final Logger LOG = getLogger(AJN_KeyAgreementBridge.class.getName());

	private static final String AJN_SHARED_SECRET_LABEL = "org.briarproject.ajn.AUTOMATIC_DISCOVERY_SHARED_SECRET";
	private static final String AJN_MASTER_KEY_LABEL = "org.briarproject.ajn.AUTOMATIC_DISCOVERY_MASTER_KEY";

	private final CryptoComponent crypto;
	private final ContactExchangeManager contactExchangeManager;
	private final EventBus eventBus;

	@Inject
	public AJN_KeyAgreementBridge(
			CryptoComponent crypto,
			ContactExchangeManager contactExchangeManager,
			EventBus eventBus) {
		this.crypto = crypto;
		this.contactExchangeManager = contactExchangeManager;
		this.eventBus = eventBus;
	}

	/**
	 * Converte i flussi della socket (InputStream/OutputStream) in una {@link DuplexTransportConnection}
	 * e deriverà in modo deterministico ed identico su entrambi i nodi la stessa masterKey mediante ECDH.
	 * Esegue quindi lo scambio dei contatti Briar, registrando il nuovo utente nel database.
	 *
	 * @param in              InputStream della Socket I/O attiva.
	 * @param out             OutputStream della Socket I/O attiva.
	 * @param localKeyPair    Coppia di chiavi del nodo locale per l'accordo Diffie-Hellman.
	 * @param remotePublicKey Chiave pubblica del nodo remoto autenticata nella Fase 4.
	 * @param localNonce      Nonce casuale generato dal nodo locale.
	 * @param remoteNonce     Nonce casuale generato dal nodo remoto.
	 * @param isInitiator     true se il nodo locale ha avviato la richiesta (ruolo Alice).
	 * @return Il nuovo {@link Contact} aggiunto con successo nel DB di Briar.
	 */
	public Contact performContactExchange(
			InputStream in,
			OutputStream out,
			KeyPair localKeyPair,
			PublicKey remotePublicKey,
			byte[] localNonce,
			byte[] remoteNonce,
			boolean isInitiator) throws IOException, DbException {

		LOG.info("[FASE 6] Avvio del ponte di Contact Exchange automatico Briar (IsInitiator: " + isInitiator + ")");

		try {
			// 1. Ordina gli input in modo deterministico in base al ruolo dell'iniziatore (Alice vs Bob)
			byte[] ourPubKeyBytes = localKeyPair.getPublic().getEncoded();
			byte[] theirPubKeyBytes = remotePublicKey.getEncoded();
			byte[][] inputs = {
					isInitiator ? localNonce : remoteNonce,
					isInitiator ? remoteNonce : localNonce,
					isInitiator ? ourPubKeyBytes : theirPubKeyBytes,
					isInitiator ? theirPubKeyBytes : ourPubKeyBytes
			};

			// 2. Calcola il segreto condiviso ECDH (Diffie-Hellman) che risulterà IDENTICO su entrambi i telefoni
			SecretKey sharedSecret = crypto.deriveSharedSecret(
					AJN_SHARED_SECRET_LABEL,
					remotePublicKey,
					localKeyPair,
					inputs
			);

			// 3. Deriva la masterKey comune condivisa per autenticare e cifrare lo scambio contatti
			SecretKey masterKey = crypto.deriveKey(AJN_MASTER_KEY_LABEL, sharedSecret);

			// 4. Incapsula i flussi di I/O della socket in una DuplexTransportConnection di Briar
			DuplexTransportConnection connection = createDuplexConnection(in, out);

			// 5. Esegue lo scambio di identità (Author, firme, proprietà di trasporto) e salva nel DB
			Contact contact = contactExchangeManager.exchangeContacts(connection, masterKey, isInitiator, true);

			LOG.info("[FASE 6] Nuovo contatto AJN registrato con successo nel DB Briar: " + contact.getAuthor().getName());

			// 6. Notifica la UI e il sistema tramite l'EventBus di Briar
			eventBus.broadcast(new ContactAddedEvent(contact.getId(), true));

			return contact;

		} catch (GeneralSecurityException e) {
			LOG.log(WARNING, "[FASE 6] Errore crittografico durante il calcolo del segreto condiviso ECDH", e);
			throw new IOException("Fallimento derivazione chiave condivisa ECDH", e);
		} catch (DbException | IOException e) {
			LOG.log(WARNING, "[FASE 6] Errore durante lo scambio ed aggiunta del contatto Briar", e);
			throw e;
		}
	}

	/**
	 * Wrapper helper per convertire InputStream e OutputStream tradizionali in una DuplexTransportConnection.
	 */
	private DuplexTransportConnection createDuplexConnection(InputStream in, OutputStream out) {
		return new DuplexTransportConnection() {
			@Override
			public TransportConnectionReader getReader() {
				return new TransportConnectionReader() {
					@Override
					public InputStream getInputStream() {
						return in;
					}

					@Override
					public void dispose(boolean exception, boolean recognised) throws IOException {
						if (exception) in.close();
					}
				};
			}

			@Override
			public TransportConnectionWriter getWriter() {
				return new TransportConnectionWriter() {
					@Override
					public long getMaxLatency() {
						return 0;
					}

					@Override
					public int getMaxIdleTime() {
						return 0;
					}

					@Override
					public boolean isLossyAndCheap() {
						return false;
					}

					@Override
					public OutputStream getOutputStream() {
						return out;
					}

					@Override
					public void dispose(boolean exception) throws IOException {
						if (exception) out.close();
					}
				};
			}

			@Override
			public TransportProperties getRemoteProperties() {
				return new TransportProperties();
			}
		};
	}
}
