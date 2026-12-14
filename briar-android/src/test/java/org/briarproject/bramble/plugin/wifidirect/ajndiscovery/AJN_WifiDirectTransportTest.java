package org.briarproject.bramble.plugin.wifidirect.ajndiscovery;

import android.app.Application;

import org.briarproject.bramble.plugin.ajndiscovery.AJN_TransportSession;
import org.briarproject.bramble.plugin.wifidirect.ajndiscovery.AJN_WifiDirectTransport.Client;
import org.briarproject.bramble.plugin.wifidirect.ajndiscovery.AJN_WifiDirectTransport.Server;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.net.InetAddress;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, manifest = Config.NONE, application = Application.class)
public class AJN_WifiDirectTransportTest {

	private static final int TEST_PORT = 59123;

	@Test
	public void testServerAndClientSocketSessionCommunication() throws Exception {
		CountDownLatch connectedLatch = new CountDownLatch(1);
		AtomicReference<AJN_TransportSession> serverSessionRef = new AtomicReference<>();

		Server server = new Server(TEST_PORT, InetAddress.getByName("127.0.0.1"), session -> {
			serverSessionRef.set(session);
			connectedLatch.countDown();
		});

		server.start();

		try (AJN_TransportSession clientSession = Client.connectSocket("127.0.0.1", TEST_PORT, "127.0.0.1", 5000)) {
			assertTrue(connectedLatch.await(5, TimeUnit.SECONDS));
			AJN_TransportSession serverSession = serverSessionRef.get();
			assertNotNull(serverSession);

			// Test client -> server write & read
			OutputStream clientOut = clientSession.getOutputStream();
			InputStream serverIn = serverSession.getInputStream();

			byte[] message = "DISCOVERY_HELLO\n".getBytes(StandardCharsets.UTF_8);
			clientOut.write(message);
			clientOut.flush();

			byte[] buffer = new byte[message.length];
			int bytesRead = serverIn.read(buffer);
			assertEquals(message.length, bytesRead);
			assertEquals("DISCOVERY_HELLO\n", new String(buffer, StandardCharsets.UTF_8));

			// Test server -> client write & read
			OutputStream serverOut = serverSession.getOutputStream();
			InputStream clientIn = clientSession.getInputStream();

			byte[] response = "DISCOVERY_HELLO_ACK\n".getBytes(StandardCharsets.UTF_8);
			serverOut.write(response);
			serverOut.flush();

			byte[] respBuffer = new byte[response.length];
			int respBytesRead = clientIn.read(respBuffer);
			assertEquals(response.length, respBytesRead);
			assertEquals("DISCOVERY_HELLO_ACK\n", new String(respBuffer, StandardCharsets.UTF_8));

			serverSession.close();
		} finally {
			server.stop();
		}
	}
}
