package org.briarproject.bramble.plugin.bluetooth.ajndiscovery;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class AJN_GattStreamTest {

	@Test
	public void transfersBothWaysAcrossWindowBoundary() throws Exception {
		AtomicReference<AJN_GattStream> a = new AtomicReference<>();
		AtomicReference<AJN_GattStream> b = new AtomicReference<>();
		a.set(new AJN_GattStream(packet -> b.get().receive(packet)));
		b.set(new AJN_GattStream(packet -> a.get().receive(packet)));
		ExecutorService executor = Executors.newFixedThreadPool(4);
		try {
			byte[] first = new byte[70_000];
			byte[] second = new byte[70_001];
			new Random(1).nextBytes(first);
			new Random(2).nextBytes(second);
			Future<?> writeA = executor.submit(() -> {
				a.get().getOutputStream().write(first);
				return null;
			});
			Future<?> writeB = executor.submit(() -> {
				b.get().getOutputStream().write(second);
				return null;
			});
			Future<byte[]> readA = executor.submit(
					() -> readExactly(a.get().getInputStream(), second.length));
			Future<byte[]> readB = executor.submit(
					() -> readExactly(b.get().getInputStream(), first.length));
			assertArrayEquals(second, readA.get(20, TimeUnit.SECONDS));
			assertArrayEquals(first, readB.get(20, TimeUnit.SECONDS));
			writeA.get(20, TimeUnit.SECONDS);
			writeB.get(20, TimeUnit.SECONDS);
			Future<?> finishA = executor.submit(() -> { a.get().finish(); return null; });
			Future<?> finishB = executor.submit(() -> { b.get().finish(); return null; });
			finishA.get(5, TimeUnit.SECONDS);
			finishB.get(5, TimeUnit.SECONDS);
			assertThrows(IOException.class, () -> a.get().getOutputStream().write(1));
		} finally {
			a.get().close();
			b.get().close();
			executor.shutdownNow();
		}
	}

	@Test
	public void rejectsOutOfOrderPackets() throws Exception {
		AJN_GattStream stream = new AJN_GattStream(packet -> { });
		try {
			byte[] packet = ByteBuffer.allocate(6).put((byte) 1)
					.putInt(1).put((byte) 42).array();
			assertThrows(IOException.class, () -> stream.receive(packet));
			assertThrows(IOException.class, () -> stream.getInputStream().read());
		} finally {
			stream.close();
		}
	}

	@Test
	public void senderFailureReachesWriter() {
		AJN_GattStream stream = new AJN_GattStream(packet -> {
			throw new IOException("send failed");
		});
		try {
			IOException e = assertThrows(IOException.class,
					() -> stream.getOutputStream().write(1));
			assertTrue(e.getMessage().contains("send failed"));
		} finally {
			stream.close();
		}
	}

	@Test
	public void closeUnblocksPendingRead() throws Exception {
		AJN_GattStream stream = new AJN_GattStream(packet -> { });
		ExecutorService executor = Executors.newSingleThreadExecutor();
		CountDownLatch started = new CountDownLatch(1);
		try {
			Future<Integer> read = executor.submit(() -> {
				started.countDown();
				return stream.getInputStream().read();
			});
			assertTrue(started.await(5, TimeUnit.SECONDS));
			stream.close();
			ExecutionException e = assertThrows(ExecutionException.class,
					() -> read.get(5, TimeUnit.SECONDS));
			assertTrue(e.getCause() instanceof IOException);
		} finally {
			stream.close();
			executor.shutdownNow();
		}
	}

	@Test
	public void deliversDataOnlyAfterGattAcknowledgement() throws Exception {
		AJN_GattStream stream = new AJN_GattStream(packet -> { });
		ExecutorService executor = Executors.newFixedThreadPool(2);
		CountDownLatch acknowledging = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		try {
			Future<Integer> read = executor.submit(() -> stream.getInputStream().read());
			Future<?> receive = executor.submit(() -> {
				byte[] packet = ByteBuffer.allocate(6).put((byte) 1)
						.putInt(0).put((byte) 42).array();
				stream.receive(packet, () -> {
					acknowledging.countDown();
					try {
						if (!release.await(5, TimeUnit.SECONDS))
							throw new IOException("Acknowledgement timed out");
					} catch (InterruptedException e) {
						Thread.currentThread().interrupt();
						throw new IOException(e);
					}
				});
				return null;
			});
			assertTrue(acknowledging.await(5, TimeUnit.SECONDS));
			assertTrue(!read.isDone());
			release.countDown();
			receive.get(5, TimeUnit.SECONDS);
			assertTrue(read.get(5, TimeUnit.SECONDS) == 42);
		} finally {
			release.countDown();
			stream.close();
			executor.shutdownNow();
		}
	}

	private byte[] readExactly(InputStream in, int size) throws IOException {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		byte[] buffer = new byte[1024];
		while (out.size() < size) {
			int n = in.read(buffer, 0, Math.min(buffer.length, size - out.size()));
			if (n < 0) throw new IOException("Unexpected EOF");
			out.write(buffer, 0, n);
		}
		return out.toByteArray();
	}
}
