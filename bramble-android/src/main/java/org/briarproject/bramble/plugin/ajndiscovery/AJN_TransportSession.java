package org.briarproject.bramble.plugin.ajndiscovery;

import org.briarproject.nullsafety.MethodsNotNullByDefault;
import org.briarproject.nullsafety.ParametersNotNullByDefault;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * Astrazione di una sessione di trasporto bidirezionale per il protocollo AJN.
 * Permette di astrarre il canale fisico sottostante (es. BLE GATT o Socket TCP Wi-Fi Direct).
 */
@MethodsNotNullByDefault
@ParametersNotNullByDefault
public interface AJN_TransportSession extends Closeable {

	/**
	 * Restituisce lo stream di input per leggere i dati inviati dal peer remoto.
	 */
	InputStream getInputStream();

	/**
	 * Restituisce lo stream di output per scrivere i dati verso il peer remoto.
	 */
	OutputStream getOutputStream();

	/**
	 * segnala il completamento ordinato dell'invio dei dati prima di chiudere la sessione.
	 */
	void finish() throws IOException;

	/**
	 * Chiude la sessione di trasporto e invalida gli stream collegati.
	 */
	@Override
	void close() throws IOException;

	/**
	 * Restituisce l'indirizzo del peer remoto (es. Indirizzo MAC Bluetooth o IP/MAC Wi-Fi Direct).
	 */
	String getPeerAddress();
}
