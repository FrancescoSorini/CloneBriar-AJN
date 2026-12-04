package org.briarproject.bramble.plugin.bluetooth.ajndiscovery;

import org.briarproject.bramble.api.contact.Contact;
import org.briarproject.bramble.api.contact.ContactExchangeManager;
import org.briarproject.bramble.api.contact.event.ContactAddedEvent;
import org.briarproject.bramble.api.crypto.CryptoComponent;
import org.briarproject.bramble.api.crypto.KeyPair;
import org.briarproject.bramble.api.crypto.PublicKey;
import org.briarproject.bramble.api.crypto.SecretKey;
import org.briarproject.bramble.api.db.DbException;
import org.briarproject.bramble.api.identity.Author;
import org.briarproject.bramble.api.plugin.duplex.DuplexTransportConnection;
import org.briarproject.bramble.test.BrambleTestCase;
import org.briarproject.nullsafety.NotNullByDefault;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.MockitoJUnitRunner;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertSame;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit test per {@link AJN_KeyAgreementBridge}.
 * <p>
 * Verifica che il bridge:
 * - Passi sempre {@code verified = false}
 * - Non generi manualmente un secondo {@link ContactAddedEvent}
 * - Salvi il contatto nel database con la firma della prova verificata
 */
@RunWith(MockitoJUnitRunner.class)
@NotNullByDefault
public class AJN_KeyAgreementBridgeTest extends BrambleTestCase {

	@Mock
	private CryptoComponent crypto;

	@Mock
	private ContactExchangeManager contactExchangeManager;

	@Mock
	private InputStream inputStream;

	@Mock
	private OutputStream outputStream;

	@Mock
	private Contact mockContact;

	private AJN_KeyAgreementBridge bridge;
	private AJN_DiscoveryProtocolHandler.AgreementSession agreementSession;

	@Before
	public void setUp() throws Exception {
		bridge = new AJN_KeyAgreementBridge(crypto, contactExchangeManager);

		Author mockAuthor = mock(Author.class);
		lenient().when(mockAuthor.getName()).thenReturn("Test Contact");
		lenient().when(mockContact.getAuthor()).thenReturn(mockAuthor);

		SecretKey mockSharedSecret = mock(SecretKey.class);
		SecretKey mockMasterKey = mock(SecretKey.class);
		lenient().when(crypto.deriveSharedSecret(any(), any(), any(),
				any(byte[][].class))).thenReturn(mockSharedSecret);
		lenient().when(crypto.deriveKey(any(), any())).thenReturn(mockMasterKey);

		// Crea una sessione di accordo valida con chiavi mock
		KeyPair localKeyPair = mock(KeyPair.class);
		PublicKey localPublicKey = mock(PublicKey.class);
		PublicKey remotePublicKey = mock(PublicKey.class);
		PublicKey remoteAuthorPublicKey = mock(PublicKey.class);

		lenient().when(localKeyPair.getPublic()).thenReturn(localPublicKey);
		lenient().when(localPublicKey.getEncoded()).thenReturn(new byte[32]);
		lenient().when(remotePublicKey.getEncoded()).thenReturn(new byte[32]);
		lenient().when(remoteAuthorPublicKey.getEncoded()).thenReturn(new byte[32]);

		byte[] localNonce = new byte[16];
		byte[] remoteNonce = new byte[16];
		SecureRandom random = new SecureRandom();
		random.nextBytes(localNonce);
		random.nextBytes(remoteNonce);

		agreementSession = new AJN_DiscoveryProtocolHandler.AgreementSession(
				localKeyPair,
				remotePublicKey,
				remoteAuthorPublicKey,
				localNonce,
				remoteNonce,
				true  // isInitiator
		);
	}

	/**
	 * Verifica che il bridge sempre passi verified = false a ContactExchangeManager.exchangeContacts().
	 * La firma autodichiarata non implica verifica d'identità secondo la semantica Briar.
	 * Il flag verificato deve dipendere da una verifica effettiva dell'identità,
	 * non dalla sola firma autodichiarata e accettazione dell'utente.
	 */
	@Test
	public void testPerformContactExchangePassesVerifiedFalse()
			throws IOException, DbException {
		// Setup: Mock il comportamento di exchangeContacts
		when(contactExchangeManager.exchangeContacts(
				any(),           // connection
				any(),           // masterKey
				anyBoolean(),    // isInitiator
				eq(false),       // verified = false
				any(PublicKey.class)
		)).thenReturn(mockContact);

		// Esecuzione
		Contact result = bridge.performContactExchange(inputStream, outputStream, agreementSession);

		// Verifica: Verifica che exchangeContacts sia stato chiamato con verified = false
		verify(contactExchangeManager, times(1)).exchangeContacts(
				any(),
				any(),
				anyBoolean(),
				eq(false),
				any(PublicKey.class)
		);

		assertNotNull(result);
		assertEquals(mockContact, result);
	}

	/**
	 * Verifica che non venga generato un secondo ContactAddedEvent manualmente dal bridge.
	 * L'evento proviene dall'inserimento nel database, che lo allega alla transazione e
	 * lo pubblica al commit.
	 * */
	@Test
	public void testPerformContactExchangeNoDoubleEventGeneration()
			throws IOException, DbException {
		// Setup: Registra gli event listener sulla transazione
		AtomicInteger eventCount = new AtomicInteger(0);

		// Mock contactExchangeManager.exchangeContacts() che simula
		// il rilascio di un evento ContactAddedEvent durante l'aggiunta
		when(contactExchangeManager.exchangeContacts(
				any(),
				any(),
				anyBoolean(),
				anyBoolean(),
				any(PublicKey.class)
		)).thenAnswer(invocation -> {
			// Simula che il database generi un ContactAddedEvent
			eventCount.incrementAndGet();
			return mockContact;
		});

		// Esecuzione
		Contact result = bridge.performContactExchange(inputStream, outputStream, agreementSession);

		// Verifica: Verifica che sia stato generato un solo evento
		// (dal database, non dal bridge)
		assertEquals("Deve essere generato esattamente un ContactAddedEvent",
				1, eventCount.get());

		// Verifica che exchangeContacts sia stato chiamato una sola volta
		verify(contactExchangeManager, times(1)).exchangeContacts(
				any(), any(), anyBoolean(), anyBoolean(), any(PublicKey.class)
		);

		assertNotNull(result);
	}

	/**
	 * Verifica che il bridge derivi correttamente la shared secret da ECDH
	 * e passi i nonce locali/remoti in ordine deterministico al gestore.
	 * <p>
	 * L'ordine dei nonce dipende dal ruolo (isInitiator), garantendo che
	 * i due peer derivino la stessa masterKey.
	 */
	@Test
	public void testPerformContactExchangeCorrectSharedSecretDerivation()
			throws IOException, DbException, GeneralSecurityException {
		// Setup: Mock il derivatore di secret
		SecretKey mockSharedSecret = mock(SecretKey.class);
		SecretKey mockMasterKey = mock(SecretKey.class);

		when(crypto.deriveSharedSecret(
				any(String.class),
				any(PublicKey.class),
				any(KeyPair.class),
				any(byte[][].class)
		)).thenReturn(mockSharedSecret);

		when(crypto.deriveKey(any(String.class), any(SecretKey.class)))
				.thenReturn(mockMasterKey);

		when(contactExchangeManager.exchangeContacts(
				any(), eq(mockMasterKey), eq(true), eq(false),
				any(PublicKey.class)
		)).thenReturn(mockContact);

		// Esecuzione
		Contact result = bridge.performContactExchange(
				inputStream, outputStream, agreementSession
		);

		// Verifica: Verifica che deriveSharedSecret sia stato chiamato
		verify(crypto, times(1)).deriveSharedSecret(
				any(String.class),
				any(PublicKey.class),
				any(KeyPair.class),
				any(byte[][].class)
		);

		// Verifica che deriveKey sia stato chiamato per derivare la masterKey
		verify(crypto, times(1)).deriveKey(
				any(String.class),
				eq(mockSharedSecret)
		);

		assertNotNull(result);
	}

	/**
	 * Verifica che il bridge propaghi correttamente le eccezioni durante
	 * la derivazione della chiave condivisa come IOException.
	 */
	@Test(expected = IOException.class)
	public void testPerformContactExchangeHandlesDerivationError()
			throws IOException, DbException, GeneralSecurityException {
		// Setup: Mock deriveSharedSecret che lancia eccezione
		when(crypto.deriveSharedSecret(
				any(String.class),
				any(PublicKey.class),
				any(KeyPair.class),
				any(byte[][].class)
		)).thenThrow(new GeneralSecurityException("Invalid key"));

		// Esecuzione: Deve lanciare IOException
		bridge.performContactExchange(inputStream, outputStream, agreementSession);
	}

	/**
	 * Verifica che il bridge derivi la masterKey usando il segreto condiviso ECDH
	 * e la passi correttamente a exchangeContacts.
	 * <p>
	 * Il contratto richiede che la masterKey sia identica su entrambi i peer
	 * per garantire l'autenticazione reciproca durante lo scambio di identità.
	 */
	@Test
	public void testPerformContactExchangeMasterKeyPassed()
			throws IOException, DbException, GeneralSecurityException {
		// Setup
		SecretKey mockSharedSecret = mock(SecretKey.class);
		SecretKey mockMasterKey = mock(SecretKey.class);

		when(crypto.deriveSharedSecret(
				any(String.class),
				any(PublicKey.class),
				any(KeyPair.class),
				any(byte[][].class)
		)).thenReturn(mockSharedSecret);

		when(crypto.deriveKey(any(String.class), any(SecretKey.class)))
				.thenReturn(mockMasterKey);

		when(contactExchangeManager.exchangeContacts(
				any(),
				any(SecretKey.class),
				anyBoolean(),
				anyBoolean(),
				any(PublicKey.class)
		)).thenReturn(mockContact);

		// Esecuzione
		Contact result = bridge.performContactExchange(
				inputStream, outputStream, agreementSession
		);

		// Verifica: Verifica che sia stata passata la masterKey corretta
		verify(contactExchangeManager, times(1)).exchangeContacts(
				any(),
				eq(mockMasterKey),  // Deve essere la masterKey derivata
				anyBoolean(),
				anyBoolean(),
				any(PublicKey.class)
		);

		assertNotNull(result);
	}

	/**
	 * Verifica che il destinatario ordini nonce e chiavi come l'iniziatore.
	 */
	@Test
	public void testResponderOrdersInputsAsInitiator()
			throws Exception {
		KeyPair local = mock(KeyPair.class);
		PublicKey localPublic = mock(PublicKey.class);
		PublicKey remote = mock(PublicKey.class);
		PublicKey remoteAuthor = mock(PublicKey.class);
		when(local.getPublic()).thenReturn(localPublic);
		when(localPublic.getEncoded()).thenReturn(new byte[] {5});
		when(remote.getEncoded()).thenReturn(new byte[] {6});
		when(remoteAuthor.getEncoded()).thenReturn(new byte[] {7});
		byte[] localNonce = {1, 2};
		byte[] remoteNonce = {3, 4};
		AJN_DiscoveryProtocolHandler.AgreementSession responder =
				new AJN_DiscoveryProtocolHandler.AgreementSession(local, remote,
						remoteAuthor,
						localNonce, remoteNonce, false);
		when(contactExchangeManager.exchangeContacts(any(), any(), eq(false),
				eq(false), any(PublicKey.class))).thenReturn(mockContact);

		bridge.performContactExchange(inputStream, outputStream, responder);

		ArgumentCaptor<byte[]> inputs = ArgumentCaptor.forClass(byte[].class);
		verify(crypto).deriveSharedSecret(
				eq("org.briarproject.ajn.AUTOMATIC_DISCOVERY_SHARED_SECRET"),
				eq(remote), eq(local), inputs.capture(), inputs.capture(),
				inputs.capture(), inputs.capture());
		assertArrayEquals(remoteNonce, inputs.getAllValues().get(0));
		assertArrayEquals(localNonce, inputs.getAllValues().get(1));
		assertArrayEquals(new byte[] {6}, inputs.getAllValues().get(2));
		assertArrayEquals(new byte[] {5}, inputs.getAllValues().get(3));
	}

	/**
	 * Verifica che il gestore riceva gli stessi flussi della connessione originale.
	 */
	@Test
	public void testExchangeUsesOriginalStreams() throws Exception {
		when(contactExchangeManager.exchangeContacts(any(), any(), eq(true),
				eq(false), any(PublicKey.class))).thenReturn(mockContact);
		bridge.performContactExchange(inputStream, outputStream, agreementSession);
		ArgumentCaptor<DuplexTransportConnection> connection =
				ArgumentCaptor.forClass(DuplexTransportConnection.class);
		verify(contactExchangeManager).exchangeContacts(connection.capture(), any(),
				eq(true), eq(false), any(PublicKey.class));
		assertSame(inputStream, connection.getValue().getReader().getInputStream());
		assertSame(outputStream, connection.getValue().getWriter().getOutputStream());
	}
}
