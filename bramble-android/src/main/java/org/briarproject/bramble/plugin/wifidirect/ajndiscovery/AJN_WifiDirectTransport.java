package org.briarproject.bramble.plugin.wifidirect.ajndiscovery;

import android.annotation.SuppressLint;
import android.net.wifi.p2p.WifiP2pConfig;
import android.net.wifi.p2p.WifiP2pDevice;
import android.net.wifi.p2p.WifiP2pInfo;
import android.net.wifi.p2p.WifiP2pManager;
import android.net.wifi.p2p.WifiP2pManager.ActionListener;
import android.net.wifi.p2p.WifiP2pManager.Channel;

import org.briarproject.bramble.plugin.ajndiscovery.AJN_TransportSession;
import org.briarproject.nullsafety.MethodsNotNullByDefault;
import org.briarproject.nullsafety.ParametersNotNullByDefault;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.logging.Logger;

import javax.annotation.Nullable;

import static java.util.logging.Level.WARNING;
import static java.util.logging.Logger.getLogger;

/**
 * Gestisce l'apertura delle socket TCP ed il ciclo di vita del trasporto Wi-Fi Direct.
 * FASE 3 dell'Implementation Plan per Wi-Fi Direct.
 */
@MethodsNotNullByDefault
@ParametersNotNullByDefault
@SuppressLint("MissingPermission")
public final class AJN_WifiDirectTransport {

	private static final Logger LOG = getLogger(AJN_WifiDirectTransport.class.getName());

	public static final int DEFAULT_PORT = 57388;
	public static final int CONNECT_TIMEOUT_MS = 30000;

	public interface IncomingListener {
		void onConnection(AJN_TransportSession session);
	}

	public interface ConnectCallback {
		void onConnected(AJN_TransportSession session);
		void onError(Exception error);
	}

	/**
	 * Sessione di trasporto concreta basata su Socket TCP bidirezionale.
	 */
	public static class SocketSession implements AJN_TransportSession {
		private final Socket socket;
		private final String peerAddress;
		private final InputStream inputStream;
		private final OutputStream outputStream;

		public SocketSession(Socket socket, String peerAddress) throws IOException {
			this.socket = socket;
			this.peerAddress = peerAddress;
			this.inputStream = socket.getInputStream();
			this.outputStream = socket.getOutputStream();
		}

		@Override
		public InputStream getInputStream() {
			return inputStream;
		}

		@Override
		public OutputStream getOutputStream() {
			return outputStream;
		}

		@Override
		public void finish() throws IOException {
			if (!socket.isClosed() && !socket.isOutputShutdown()) {
				socket.shutdownOutput();
			}
		}

		@Override
		public void close() throws IOException {
			if (!socket.isClosed()) {
				socket.close();
			}
		}

		@Override
		public String getPeerAddress() {
			return peerAddress;
		}

		public Socket getSocket() {
			return socket;
		}
	}

	/**
	 * Server TCP per l'ascolto delle connessioni in ingresso Wi-Fi Direct.
	 */
	public static class Server {
		private final int port;
		private final IncomingListener listener;
		@Nullable
		private final InetAddress bindAddress;
		@Nullable
		private ServerSocket serverSocket;
		@Nullable
		private ExecutorService acceptExecutor;
		private volatile boolean running;

		public Server(IncomingListener listener) {
			this(DEFAULT_PORT, listener);
		}

		public Server(int port, IncomingListener listener) {
			this(port, null, listener);
		}

		public Server(int port, @Nullable InetAddress bindAddress, IncomingListener listener) {
			this.port = port;
			this.bindAddress = bindAddress;
			this.listener = listener;
		}

		public synchronized void start() throws IOException {
			if (running) return;
			serverSocket = new ServerSocket(port, 50, bindAddress);
			running = true;
			acceptExecutor = Executors.newSingleThreadExecutor();
			ServerSocket listeningSocket = serverSocket;
			acceptExecutor.submit(() -> acceptLoop(listeningSocket));
			LOG.info("Server TCP Wi-Fi Direct avviato sulla porta " + port);
		}

		private void acceptLoop(ServerSocket listeningSocket) {
			while (running && !listeningSocket.isClosed()) {
				try {
					Socket socket = listeningSocket.accept();
					String hostAddr = (socket.getInetAddress() != null) ? socket.getInetAddress().getHostAddress() : null;
					String peerAddress = (hostAddr != null) ? hostAddr : "unknown";
					LOG.info("Connessione TCP in ingresso accettata da: " + peerAddress);
					SocketSession session = new SocketSession(socket, peerAddress);
					listener.onConnection(session);
				} catch (IOException e) {
					if (running) {
						LOG.log(WARNING, "Errore nell'acceptLoop del Server Wi-Fi Direct", e);
					}
				}
			}
		}

		public synchronized void stop() {
			running = false;
			if (serverSocket != null) {
				try {
					serverSocket.close();
				} catch (IOException e) {
					LOG.log(WARNING, "Errore durante la chiusura del ServerSocket", e);
				} finally {
					serverSocket = null;
				}
			}
			if (acceptExecutor != null) {
				acceptExecutor.shutdownNow();
				acceptExecutor = null;
			}
			LOG.info("Server TCP Wi-Fi Direct arrestato");
		}
	}

	/**
	 * Client TCP per la connessione verso il Group Owner o nodo remoto Wi-Fi Direct.
	 */
	public static class Client {

		/**
		 * Apre una connessione Socket diretta verso l'host e la porta specificata.
		 */
		public static SocketSession connectSocket(String host, int port, String peerAddress,
				int timeoutMs) throws IOException {
			Socket socket = new Socket();
			try {
				socket.connect(new InetSocketAddress(host, port), timeoutMs);
				return new SocketSession(socket, peerAddress);
			} catch (IOException e) {
				socket.close();
				throw e;
			}
		}

		/**
		 * Avvia l'accoppiamento P2P tramite WifiP2pManager e successivamente connette il Socket TCP.
		 */
		public static void connectWifiP2pAndSocket(
				WifiP2pManager manager,
				Channel channel,
				WifiP2pDevice device,
				ConnectCallback callback) {

			WifiP2pConfig config = new WifiP2pConfig();
			config.deviceAddress = device.deviceAddress;

			manager.connect(channel, config, new ActionListener() {
				@Override
				public void onSuccess() {
					LOG.info("Connessione Wi-Fi P2P avviata verso " + device.deviceName);
					manager.requestConnectionInfo(channel, (WifiP2pInfo info) -> {
						if (info.groupFormed && info.groupOwnerAddress != null) {
							String host = info.groupOwnerAddress.getHostAddress();
							if (host == null) {
								callback.onError(new IOException("Group Owner IP is null"));
								return;
							}
							LOG.info("Gruppo P2P formato. Connessione al Group Owner: " + host);
							Executors.newSingleThreadExecutor().submit(() -> {
								try {
									SocketSession session = connectSocket(host, DEFAULT_PORT,
											device.deviceAddress, CONNECT_TIMEOUT_MS);
									callback.onConnected(session);
								} catch (IOException e) {
									LOG.log(WARNING, "Impossibile aprire il Socket TCP verso " + host, e);
									callback.onError(e);
								}
							});
						} else {
							callback.onError(new IOException("Impossibile formare il gruppo P2P"));
						}
					});
				}

				@Override
				public void onFailure(int reason) {
					LOG.warning("Errore durante la connessione Wi-Fi P2P: " + reason);
					callback.onError(new IOException("Wi-Fi P2P connect failed, reason: " + reason));
				}
			});
		}
	}
}
