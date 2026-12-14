package org.briarproject.bramble.plugin.bluetooth.ajndiscovery;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattServer;
import android.bluetooth.BluetoothGattServerCallback;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.BluetoothStatusCodes;
import android.content.Context;
import android.os.Build;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

import javax.annotation.Nullable;

import org.briarproject.bramble.plugin.ajndiscovery.AJN_TransportSession;

import static android.bluetooth.BluetoothGatt.GATT_FAILURE;
import static android.bluetooth.BluetoothGatt.GATT_SUCCESS;
import static android.bluetooth.BluetoothGattCharacteristic.PERMISSION_WRITE;
import static android.bluetooth.BluetoothGattCharacteristic.PROPERTY_INDICATE;
import static android.bluetooth.BluetoothGattCharacteristic.PROPERTY_WRITE;
import static android.bluetooth.BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT;
import static org.briarproject.bramble.plugin.bluetooth.ajndiscovery.AJN_BrambleBLEDiscoveryEngine.AJN_SERVICE_UUID;

@SuppressLint("MissingPermission")
public final class AJN_GattTransport {

	private static final Logger LOG = Logger.getLogger(AJN_GattTransport.class.getName());
	private static final UUID CLIENT_TO_SERVER =
			UUID.fromString("6d560001-cb7c-4c62-9fd0-80ba61996b21");
	private static final UUID SERVER_TO_CLIENT =
			UUID.fromString("6d560002-cb7c-4c62-9fd0-80ba61996b21");
	private static final UUID CCCD =
			UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");
	private static final long TIMEOUT_MS = TimeUnit.SECONDS.toMillis(30);

	public interface IncomingListener {
		void onConnection(Session session);
	}

	public abstract static class Session implements Closeable, AJN_TransportSession {
		private final Object operationLock = new Object();
		private final AJN_GattStream stream = new AJN_GattStream(this::sendPacket);
		private boolean operationPending, closed;
		@Nullable private IOException error;

		public abstract BluetoothDevice getDevice();
		protected abstract boolean beginSend(byte[] packet);
		protected abstract void disconnect();

		@Override
		public String getPeerAddress() {
			return getDevice().getAddress();
		}

		@Override
		public InputStream getInputStream() {
			return stream.getInputStream();
		}

		@Override
		public OutputStream getOutputStream() {
			return stream.getOutputStream();
		}

		@Override
		public void finish() throws IOException {
			stream.finish();
		}

		private void sendPacket(byte[] packet) throws IOException {
			synchronized (operationLock) {
				checkOpen();
				if (operationPending) throw new IOException("GATT operation already pending");
				operationPending = true;
				boolean started;
				try {
					started = beginSend(packet);
				} catch (SecurityException | IllegalStateException e) {
					operationPending = false;
					throw new IOException("Could not start GATT write", e);
				}
				if (!started) {
					operationPending = false;
					throw new IOException("Could not start GATT write");
				}
				long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(TIMEOUT_MS);
				while (operationPending) {
					checkOpen();
					waitUntil(operationLock, end);
				}
				checkOpen();
			}
		}

		protected final void completeSend(int status) {
			synchronized (operationLock) {
				if (!operationPending) return;
				operationPending = false;
				if (status != GATT_SUCCESS)
					failLocked(new IOException("GATT write failed: " + status));
				operationLock.notifyAll();
			}
		}

		protected final void receive(byte[] value) throws IOException {
			stream.receive(value.clone());
		}

		protected final void receive(byte[] value, AJN_GattStream.PacketReceipt receipt)
				throws IOException {
			stream.receive(value.clone(), receipt);
		}

		protected final void fail(IOException cause) {
			synchronized (operationLock) {
				failLocked(cause);
			}
		}

		private void failLocked(IOException cause) {
			if (error == null) error = cause;
			stream.fail(cause);
			operationLock.notifyAll();
		}

		protected final void checkOpen() throws IOException {
			if (error != null) throw error;
			if (closed) throw new IOException("GATT connection closed");
		}

		@Override
		public final void close() {
			synchronized (operationLock) {
				if (closed) return;
				closed = true;
				stream.close();
				operationLock.notifyAll();
			}
			try {
				disconnect();
			} catch (SecurityException e) {
				LOG.log(Level.WARNING, "Could not disconnect GATT session", e);
			}
		}
	}

	public static final class Server implements Closeable {
		private final Object lock = new Object();
		private final BluetoothManager manager;
		private final Context context;
		private final IncomingListener listener;
		@Nullable private BluetoothGattServer server;
		@Nullable private ServerSession session;
		private boolean added, closed;
		@Nullable private IOException error;
		private BluetoothGattCharacteristic outbound;

		public Server(Context context, IncomingListener listener) throws IOException {
			this.context = context;
			this.listener = listener;
			manager = (BluetoothManager) context.getSystemService(Context.BLUETOOTH_SERVICE);
			if (manager == null) throw new IOException("Bluetooth manager unavailable");
		}

		public void start() throws IOException {
			BluetoothGattService service = new BluetoothGattService(AJN_SERVICE_UUID,
					BluetoothGattService.SERVICE_TYPE_PRIMARY);
			BluetoothGattCharacteristic inbound = new BluetoothGattCharacteristic(
					CLIENT_TO_SERVER, PROPERTY_WRITE, PERMISSION_WRITE);
			outbound = new BluetoothGattCharacteristic(SERVER_TO_CLIENT, PROPERTY_INDICATE, 0);
			outbound.addDescriptor(new BluetoothGattDescriptor(CCCD,
					BluetoothGattDescriptor.PERMISSION_READ |
							BluetoothGattDescriptor.PERMISSION_WRITE));
			service.addCharacteristic(inbound);
			service.addCharacteristic(outbound);
			synchronized (lock) {
				if (closed) throw new IOException("GATT server closed");
				server = manager.openGattServer(context, callback);
				if (server == null) throw new IOException("Could not open GATT server");
				if (!server.addService(service)) throw new IOException("Could not add GATT service");
				long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(TIMEOUT_MS);
				while (!added && error == null && !closed) waitUntil(lock, end);
				if (error != null) throw error;
				if (closed) throw new IOException("GATT server closed");
			}
		}

		@Override
		public void close() {
			BluetoothGattServer s;
			ServerSession c;
			synchronized (lock) {
				if (closed) return;
				closed = true;
				s = server;
				server = null;
				c = session;
				session = null;
				lock.notifyAll();
			}
			if (c != null) c.close();
			if (s != null) {
				try {
					s.close();
				} catch (SecurityException e) {
					LOG.log(Level.WARNING, "Could not close GATT server", e);
				}
			}
		}

		private final BluetoothGattServerCallback callback = new BluetoothGattServerCallback() {
			@Override
			public void onServiceAdded(int status, BluetoothGattService service) {
				synchronized (lock) {
					if (!AJN_SERVICE_UUID.equals(service.getUuid())) return;
					if (status == GATT_SUCCESS) added = true;
					else error = new IOException("GATT service registration failed: " + status);
					lock.notifyAll();
				}
			}

			@Override
			public void onConnectionStateChange(BluetoothDevice device, int status, int state) {
				ServerSession old = null;
				BluetoothGattServer s;
				synchronized (lock) {
					s = server;
					if (state == BluetoothProfile.STATE_CONNECTED && status == GATT_SUCCESS) {
						if (!closed && session == null && s != null)
							session = new ServerSession(Server.this, s, device);
						else if (s != null) s.cancelConnection(device);
					} else if (session != null && session.device.equals(device)) {
						old = session;
						session = null;
					}
				}
				if (old != null) {
					old.fail(new IOException("GATT peer disconnected: " + status));
					old.close();
				}
			}

			@Override
			public void onDescriptorWriteRequest(BluetoothDevice device, int requestId,
					BluetoothGattDescriptor descriptor, boolean preparedWrite,
					boolean responseNeeded, int offset, byte[] value) {
				ServerSession c;
				BluetoothGattServer s;
				synchronized (lock) {
					c = session;
					s = server;
				}
				boolean valid = c != null && c.device.equals(device) && s != null &&
						CCCD.equals(descriptor.getUuid()) &&
						SERVER_TO_CLIENT.equals(descriptor.getCharacteristic().getUuid()) &&
						!preparedWrite && responseNeeded && offset == 0 &&
						Arrays.equals(value, BluetoothGattDescriptor.ENABLE_INDICATION_VALUE);
				if (valid && c.markReady()) listener.onConnection(c);
				if (s != null && responseNeeded &&
						!s.sendResponse(device, requestId,
								valid ? GATT_SUCCESS : GATT_FAILURE, 0, null) && c != null)
					c.close();
				if (!valid && c != null && c.device.equals(device)) c.close();
			}

			@Override
			public void onDescriptorReadRequest(BluetoothDevice device, int requestId,
					int offset, BluetoothGattDescriptor descriptor) {
				ServerSession c;
				BluetoothGattServer s;
				synchronized (lock) {
					c = session;
					s = server;
				}
				boolean valid = c != null && c.device.equals(device) && offset == 0 &&
						CCCD.equals(descriptor.getUuid()) &&
						SERVER_TO_CLIENT.equals(descriptor.getCharacteristic().getUuid());
				if (s != null && !s.sendResponse(device, requestId,
						valid ? GATT_SUCCESS : GATT_FAILURE, 0,
						!valid ? null : c.ready ? BluetoothGattDescriptor.ENABLE_INDICATION_VALUE :
								BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE) && c != null)
					c.close();
			}

			@Override
			public void onCharacteristicWriteRequest(BluetoothDevice device, int requestId,
					BluetoothGattCharacteristic characteristic, boolean preparedWrite,
					boolean responseNeeded, int offset, byte[] value) {
				ServerSession c;
				BluetoothGattServer s;
				synchronized (lock) {
					c = session;
					s = server;
				}
				boolean valid = c != null && c.device.equals(device) && c.ready &&
						CLIENT_TO_SERVER.equals(characteristic.getUuid()) &&
						!preparedWrite && responseNeeded && offset == 0 && value != null;
				if (valid && s != null) {
					try {
						c.receive(value, () -> {
							if (!s.sendResponse(device, requestId, GATT_SUCCESS, 0, null))
								throw new IOException("Could not acknowledge GATT write");
						});
						return;
					} catch (IOException e) {
						c.fail(e);
					}
				}
				if (s != null && responseNeeded)
					s.sendResponse(device, requestId, GATT_FAILURE, 0, null);
				if (c != null && c.device.equals(device)) c.close();
			}

			@Override
			public void onNotificationSent(BluetoothDevice device, int status) {
				ServerSession c;
				synchronized (lock) {
					c = session;
				}
				if (c != null && c.device.equals(device)) c.completeSend(status);
			}
		};
	}

	private static final class ServerSession extends Session {
		private final Server owner;
		private final BluetoothGattServer server;
		private final BluetoothDevice device;
		private volatile boolean ready;

		private ServerSession(Server owner, BluetoothGattServer server, BluetoothDevice device) {
			this.owner = owner;
			this.server = server;
			this.device = device;
		}

		private synchronized boolean markReady() {
			if (ready) return false;
			ready = true;
			return true;
		}

		@Override
		public BluetoothDevice getDevice() {
			return device;
		}

		@Override
		protected boolean beginSend(byte[] packet) {
			if (!ready) return false;
			if (Build.VERSION.SDK_INT >= 33)
				return server.notifyCharacteristicChanged(device, owner.outbound, true, packet)
						== BluetoothStatusCodes.SUCCESS;
			owner.outbound.setValue(packet);
			return server.notifyCharacteristicChanged(device, owner.outbound, true);
		}

		@Override
		protected void disconnect() {
			synchronized (owner.lock) {
				if (owner.session == this) owner.session = null;
			}
			server.cancelConnection(device);
		}
	}

	public static final class Client extends Session {
		private final Object readyLock = new Object();
		private final Context context;
		private final BluetoothDevice device;
		@Nullable private volatile BluetoothGatt gatt;
		@Nullable private volatile BluetoothGattCharacteristic inbound;
		private volatile boolean ready, stopped;
		@Nullable private IOException setupError;

		public Client(Context context, BluetoothDevice device) {
			this.context = context;
			this.device = device;
		}

		public void connect() throws IOException {
			synchronized (readyLock) {
				if (stopped) throw new IOException("GATT client closed");
				try {
					if (Build.VERSION.SDK_INT >= 23)
						gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE);
					else gatt = device.connectGatt(context, false, callback);
				} catch (SecurityException e) {
					throw new IOException("Bluetooth permission denied", e);
				}
				if (gatt == null) throw new IOException("Could not start GATT connection");
				long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(TIMEOUT_MS);
				while (!ready && setupError == null && !stopped) waitUntil(readyLock, end);
				if (setupError != null) throw setupError;
				if (stopped) throw new IOException("GATT client closed");
			}
		}

		@Override
		public BluetoothDevice getDevice() {
			return device;
		}

		@Override
		protected boolean beginSend(byte[] packet) {
			BluetoothGatt g = gatt;
			BluetoothGattCharacteristic c = inbound;
			if (g == null || c == null || !ready) return false;
			if (Build.VERSION.SDK_INT >= 33)
				return g.writeCharacteristic(c, packet, WRITE_TYPE_DEFAULT)
						== BluetoothStatusCodes.SUCCESS;
			c.setWriteType(WRITE_TYPE_DEFAULT);
			c.setValue(packet);
			return g.writeCharacteristic(c);
		}

		@Override
		protected void disconnect() {
			BluetoothGatt g;
			synchronized (readyLock) {
				stopped = true;
				g = gatt;
				gatt = null;
				readyLock.notifyAll();
			}
			if (g != null) {
				try {
					g.disconnect();
				} finally {
					g.close();
				}
			}
		}

		private void setupFailed(String message) {
			IOException e = new IOException(message);
			synchronized (readyLock) {
				if (setupError == null) setupError = e;
				readyLock.notifyAll();
			}
			fail(e);
		}

		private final BluetoothGattCallback callback = new BluetoothGattCallback() {
			@Override
			public void onConnectionStateChange(BluetoothGatt g, int status, int state) {
				if (stopped) return;
				if (status != GATT_SUCCESS || state == BluetoothProfile.STATE_DISCONNECTED) {
					setupFailed("GATT disconnected: " + status);
				} else if (state == BluetoothProfile.STATE_CONNECTED) {
					try {
						if (!g.discoverServices()) setupFailed("Could not discover GATT services");
					} catch (SecurityException | IllegalStateException e) {
						setupFailed("Could not discover GATT services: " + e.getMessage());
					}
				}
			}

			@Override
			public void onServicesDiscovered(BluetoothGatt g, int status) {
				if (stopped) return;
				if (status != GATT_SUCCESS) {
					setupFailed("GATT service discovery failed: " + status);
					return;
				}
				try {
					configureService(g);
				} catch (SecurityException | IllegalStateException e) {
					setupFailed("Could not configure GATT service: " + e.getMessage());
				}
			}

			private void configureService(BluetoothGatt g) {
				BluetoothGattService service = g.getService(AJN_SERVICE_UUID);
				BluetoothGattCharacteristic out = service == null ? null :
						service.getCharacteristic(SERVER_TO_CLIENT);
				inbound = service == null ? null : service.getCharacteristic(CLIENT_TO_SERVER);
				BluetoothGattDescriptor descriptor = out == null ? null : out.getDescriptor(CCCD);
				if (inbound == null || out == null || descriptor == null ||
						(inbound.getProperties() & PROPERTY_WRITE) == 0 ||
						(out.getProperties() & PROPERTY_INDICATE) == 0 ||
						!g.setCharacteristicNotification(out, true)) {
					setupFailed("AJN GATT service is incomplete");
					return;
				}
				boolean started;
				if (Build.VERSION.SDK_INT >= 33)
					started = g.writeDescriptor(descriptor,
							BluetoothGattDescriptor.ENABLE_INDICATION_VALUE)
							== BluetoothStatusCodes.SUCCESS;
				else {
					descriptor.setValue(BluetoothGattDescriptor.ENABLE_INDICATION_VALUE);
					started = g.writeDescriptor(descriptor);
				}
				if (!started) setupFailed("Could not enable GATT indications");
			}

			@Override
			public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor descriptor,
					int status) {
				if (!CCCD.equals(descriptor.getUuid()) ||
						!SERVER_TO_CLIENT.equals(descriptor.getCharacteristic().getUuid()) ||
						status != GATT_SUCCESS) {
					setupFailed("GATT indication setup failed: " + status);
					return;
				}
				synchronized (readyLock) {
					if (!stopped) ready = true;
					readyLock.notifyAll();
				}
			}

			@Override
			public void onCharacteristicWrite(BluetoothGatt g,
					BluetoothGattCharacteristic characteristic, int status) {
				if (CLIENT_TO_SERVER.equals(characteristic.getUuid())) completeSend(status);
			}

			@Override
			public void onCharacteristicChanged(BluetoothGatt g,
					BluetoothGattCharacteristic characteristic) {
				if (Build.VERSION.SDK_INT < 33)
					handlePacket(characteristic, characteristic.getValue());
			}

			@Override
			public void onCharacteristicChanged(BluetoothGatt g,
					BluetoothGattCharacteristic characteristic, byte[] value) {
				handlePacket(characteristic, value);
			}
		};

		private void handlePacket(BluetoothGattCharacteristic c, @Nullable byte[] value) {
			if (!SERVER_TO_CLIENT.equals(c.getUuid()) || value == null) {
				setupFailed("Invalid GATT indication");
				return;
			}
			try {
				receive(value);
			} catch (IOException e) {
				fail(e);
			}
		}
	}

	private static void waitUntil(Object lock, long end) throws IOException {
		long remaining = end - System.nanoTime();
		if (remaining <= 0) throw new IOException("GATT operation timed out");
		try {
			TimeUnit.NANOSECONDS.timedWait(lock, remaining);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new IOException("GATT operation interrupted", e);
		}
	}

	private AJN_GattTransport() { }
}
