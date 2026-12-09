package org.briarproject.bramble.plugin.bluetooth.ajndiscovery;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Queue;
import java.util.concurrent.TimeUnit;

import javax.annotation.Nullable;

/**
 * A bounded byte stream over ordered, acknowledged GATT packets.
 * The packet sender must not invoke {@link #receive(byte[])} while holding a
 * lock needed by its send operation.
 */
public final class AJN_GattStream implements Closeable {

	public interface PacketSender {
		void send(byte[] packet) throws IOException;
	}

	public interface PacketReceipt {
		void acknowledge() throws IOException;
	}

	private static final int BUFFER_SIZE = 64 * 1024;
	private static final int MAX_PACKET_SIZE = 20;
	private static final int HEADER_SIZE = 5;
	private static final byte DATA = 1, WINDOW = 2, FIN = 3;
	private static final long WAIT_MS = TimeUnit.SECONDS.toMillis(30);
	private static final long READ_WAIT_MS = TimeUnit.MINUTES.toMillis(3);

	private final PacketSender sender;
	private final Object lock = new Object();
	private final Queue<byte[]> received = new ArrayDeque<>();
	private final InputStream input = new StreamInput();
	private final OutputStream output = new StreamOutput();
	@Nullable private byte[] pendingData;
	@Nullable private IOException error;
	private int readOffset, buffered;
	private long sent, consumed, advertisedConsumed, remoteLimit = BUFFER_SIZE;
	private long receiveSequence, sendSequence, sentPackets, completedPackets;
	private long pendingWindow = -1;
	private boolean remoteFin, closed, outputFinished;

	public AJN_GattStream(PacketSender sender) {
		this.sender = sender;
		Thread thread = new Thread(this::sendLoop, "AjnGattSender");
		thread.setDaemon(true);
		thread.start();
	}

	public InputStream getInputStream() {
		return input;
	}

	public OutputStream getOutputStream() {
		return output;
	}

	public void receive(byte[] packet) throws IOException {
		receive(packet, () -> { });
	}

	public void receive(byte[] packet, PacketReceipt receipt) throws IOException {
		synchronized (lock) {
			checkOpen();
			if (packet.length == 0 || packet.length > MAX_PACKET_SIZE)
				throw failLocked("Invalid GATT packet length");
			ByteBuffer b = ByteBuffer.wrap(packet);
			byte type = b.get();
			if (type == DATA) {
				if (packet.length <= HEADER_SIZE || remoteFin)
					throw failLocked("Invalid GATT data packet");
				long seq = b.getInt() & 0xffffffffL;
				if (seq != receiveSequence || receiveSequence > 0xffffffffL)
					throw failLocked("Invalid GATT packet sequence");
				int size = b.remaining();
				if (size > BUFFER_SIZE - buffered)
					throw failLocked("GATT receive buffer overflow");
				byte[] data = new byte[size];
				b.get(data);
				received.add(data);
				buffered += size;
				receiveSequence++;
			} else if (type == WINDOW) {
				if (packet.length != 9)
					throw failLocked("Invalid GATT window packet");
				long limit = b.getLong();
				if (limit < remoteLimit || limit < sent ||
						limit - sent > BUFFER_SIZE)
					throw failLocked("Invalid GATT receive window");
				remoteLimit = limit;
			} else if (type == FIN) {
				if (packet.length != 1 || remoteFin)
					throw failLocked("Invalid GATT close packet");
				remoteFin = true;
				pendingWindow = -1;
			} else {
				throw failLocked("Unknown GATT packet type");
			}
			try {
				receipt.acknowledge();
			} catch (IOException e) {
				if (error == null) error = e;
				lock.notifyAll();
				throw e;
			}
			lock.notifyAll();
		}
	}

	public void fail(IOException cause) {
		synchronized (lock) {
			if (error == null) error = cause;
			lock.notifyAll();
		}
	}

	@Override
	public void close() {
		synchronized (lock) {
			closed = true;
			lock.notifyAll();
		}
	}

	public void finish() throws IOException {
		synchronized (output) {
			synchronized (lock) {
				checkOpen();
				if (outputFinished) return;
				outputFinished = true;
				long end = deadline(WAIT_MS);
				while (pendingData != null) await(end);
				pendingData = new byte[] {FIN};
				long packetNumber = ++sentPackets;
				lock.notifyAll();
				while (completedPackets < packetNumber || !remoteFin)
					await(end);
			}
		}
	}

	private IOException failLocked(String message) {
		IOException e = new IOException(message);
		if (error == null) error = e;
		lock.notifyAll();
		return e;
	}

	private void checkOpen() throws IOException {
		if (error != null) throw error;
		if (closed) throw new IOException("GATT stream closed");
	}

	private void await(long deadline) throws IOException {
		long remaining = deadline - System.nanoTime();
		if (remaining <= 0) throw failLocked("GATT stream timed out");
		try {
			TimeUnit.NANOSECONDS.timedWait(lock, remaining);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new IOException("GATT stream interrupted", e);
		}
		checkOpen();
	}

	private static long deadline(long timeoutMs) {
		return System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
	}

	private void sendLoop() {
		while (true) {
			byte[] packet;
			boolean data;
			synchronized (lock) {
				while (!closed && error == null &&
						pendingWindow < 0 && pendingData == null) {
					try {
						lock.wait();
					} catch (InterruptedException e) {
						Thread.currentThread().interrupt();
						failLocked("GATT sender interrupted");
						return;
					}
				}
				if (closed || error != null) {
					lock.notifyAll();
					return;
				}
				data = pendingWindow < 0;
				if (data) {
					packet = pendingData;
					pendingData = null;
				} else {
					packet = ByteBuffer.allocate(9).put(WINDOW)
							.putLong(pendingWindow).array();
					pendingWindow = -1;
				}
			}
			try {
				sender.send(packet);
			} catch (IOException e) {
				fail(e);
				continue;
			}
			synchronized (lock) {
				if (data) completedPackets++;
				lock.notifyAll();
			}
		}
	}

	private final class StreamInput extends InputStream {
		@Override
		public int read() throws IOException {
			byte[] one = new byte[1];
			return read(one, 0, 1) == -1 ? -1 : one[0] & 0xff;
		}

		@Override
		public int read(byte[] b, int off, int len) throws IOException {
			if (off < 0 || len < 0 || off > b.length - len)
				throw new IndexOutOfBoundsException();
			if (len == 0) return 0;
			synchronized (lock) {
				checkOpen();
				long end = deadline(READ_WAIT_MS);
				while (received.isEmpty() && !remoteFin) {
					checkOpen();
					await(end);
				}
				if (received.isEmpty()) return -1;
				byte[] data = received.peek();
				int count = Math.min(len, data.length - readOffset);
				System.arraycopy(data, readOffset, b, off, count);
				readOffset += count;
				if (readOffset == data.length) {
					received.remove();
					readOffset = 0;
				}
				buffered -= count;
				consumed += count;
				if (!remoteFin && consumed - advertisedConsumed >= BUFFER_SIZE / 4) {
					advertisedConsumed = consumed;
					pendingWindow = consumed + BUFFER_SIZE;
					lock.notifyAll();
				}
				return count;
			}
		}

		@Override
		public void close() {
			AJN_GattStream.this.close();
		}
	}

	private final class StreamOutput extends OutputStream {
		@Override
		public void write(int b) throws IOException {
			write(new byte[] {(byte) b}, 0, 1);
		}

		@Override
		public synchronized void write(byte[] b, int off, int len)
				throws IOException {
			if (off < 0 || len < 0 || off > b.length - len)
				throw new IndexOutOfBoundsException();
			while (len > 0) {
				synchronized (lock) {
					long end = deadline(WAIT_MS);
					int count = Math.min(len, MAX_PACKET_SIZE - HEADER_SIZE);
					while (pendingData != null || sent + count > remoteLimit) {
						checkOpen();
						if (outputFinished) throw new IOException("GATT output closed");
						await(end);
					}
					checkOpen();
					if (outputFinished) throw new IOException("GATT output closed");
					if (sendSequence > 0xffffffffL)
						throw failLocked("GATT sequence exhausted");
					byte[] packet = ByteBuffer.allocate(HEADER_SIZE + count)
							.put(DATA).putInt((int) sendSequence++)
							.put(Arrays.copyOfRange(b, off, off + count)).array();
					pendingData = packet;
					sent += count;
					long packetNumber = ++sentPackets;
					lock.notifyAll();
					while (completedPackets < packetNumber) {
						checkOpen();
						await(end);
					}
					off += count;
					len -= count;
				}
			}
		}

		@Override
		public void close() {
			AJN_GattStream.this.close();
		}
	}
}
