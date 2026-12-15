package org.ihtsdo.otf.utils;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class ZipFileUtilsTest {

	private static final int MB = 1024 * 1024;

	@TempDir
	Path tempDir;

	@Test
	void extractsWithFolderStructure() throws IOException {
		File zip = zip(Map.of("root/a.txt", "a".getBytes(), "root/sub/b.txt", "b".getBytes()));
		Path out = Files.createDirectory(tempDir.resolve("out"));

		ZipFileUtils.extractZipFile(zip, out.toString());

		assertEquals("a", Files.readString(out.resolve("root/a.txt")));
		assertEquals("b", Files.readString(out.resolve("root/sub/b.txt")));
	}

	@Test
	void extractsFilesToOneFolder() throws IOException {
		File zip = zip(Map.of("root/a.txt", "a".getBytes(), "root/sub/b.txt", "b".getBytes()));
		Path out = Files.createDirectory(tempDir.resolve("out"));

		ZipFileUtils.extractFilesFromZipToOneFolder(zip, out.toString());

		assertEquals("a", Files.readString(out.resolve("a.txt")));
		assertEquals("b", Files.readString(out.resolve("b.txt")));
	}

	@Test
	void rejectsDeclaredTotalOverLimitBeforeWriting() throws IOException {
		File zip = zip(Map.of("a.txt", new byte[600], "b.txt", new byte[600]));
		Path out = Files.createDirectory(tempDir.resolve("out"));

		String outDir = out.toString();
		ZipExtractionLimits limits = new ZipExtractionLimits(1000, 10, 0);
		IOException e = assertThrows(IOException.class, () -> ZipFileUtils.extractFilesFromZipToOneFolder(zip, outDir, limits));

		assertTrue(e.getMessage().startsWith("Total uncompressed size exceeds limit."), e.getMessage());
		assertEmpty(out);
	}

	@Test
	void rejectsTooManyEntries() throws IOException {
		File zip = zip(Map.of("a.txt", new byte[1], "b.txt", new byte[1], "c.txt", new byte[1]));
		Path out = Files.createDirectory(tempDir.resolve("out"));

		String outDir = out.toString();
		ZipExtractionLimits limits = new ZipExtractionLimits(1000, 2, 0);
		IOException e = assertThrows(IOException.class, () -> ZipFileUtils.extractFilesFromZipToOneFolder(zip, outDir, limits));

		assertTrue(e.getMessage().startsWith("Too many entries"), e.getMessage());
	}

	@Test
	void rejectsEntryLargerThanItsHeaderAndCleansUp() throws IOException {
		Map<String, byte[]> entries = new LinkedHashMap<>();
		entries.put("small.txt", "small".getBytes());
		entries.put("liar.bin", new byte[4 * MB]);
		File zip = zip(entries);
		setDeclaredSize(zip, "liar.bin", 1000);
		Path out = Files.createDirectory(tempDir.resolve("out"));
		Path existing = Files.writeString(out.resolve("existing.txt"), "keep");

		String outDir = out.toString();
		IOException e = assertThrows(IOException.class, () -> ZipFileUtils.extractZipFile(zip, outDir));

		assertTrue(e.getMessage().contains("larger than its declared size"), e.getMessage());
		try (Stream<Path> files = Files.list(out)) {
			assertEquals(List.of(existing), files.toList());
		}
		assertEquals("keep", Files.readString(existing));
	}

	@Test
	void failedExtractionDoesNotDeleteAFileThatWasAlreadyThere() throws IOException {
		File zip = zip(Map.of("existing.txt", new byte[4 * MB]));
		setDeclaredSize(zip, "existing.txt", 1000);
		Path out = Files.createDirectory(tempDir.resolve("out"));
		Path existing = Files.writeString(out.resolve("existing.txt"), "keep");

		String outDir = out.toString();
		IOException e = assertThrows(IOException.class, () -> ZipFileUtils.extractZipFile(zip, outDir));

		assertTrue(e.getMessage().contains("larger than its declared size"), e.getMessage());
		// It was overwritten before the failure, but the cleanup must not delete it.
		assertTrue(Files.exists(existing));
	}

	@Test
	void flatteningSameNamedFilesKeepsTheLastEntryWhole() throws IOException {
		Map<String, byte[]> entries = new LinkedHashMap<>();
		entries.put("dirA/Readme.txt", "A".repeat(MB).getBytes());
		entries.put("dirB/Readme.txt", "B".repeat(1000).getBytes());
		File zip = zip(entries);
		Path out = Files.createDirectory(tempDir.resolve("out"));

		ZipFileUtils.extractFilesFromZipToOneFolder(zip, out.toString());

		assertEquals("B".repeat(1000), Files.readString(out.resolve("Readme.txt")));
	}

	@Test
	void rejectsHighCompressionRatioWhenEnabled()throws IOException {
		File zip = zip(Map.of("dir/zeros.bin", new byte[5 * MB]));
		Path out = Files.createDirectory(tempDir.resolve("out"));

		String outDir = out.toString();
		ZipExtractionLimits limits = new ZipExtractionLimits(100L * MB, 10, 100);
		IOException e = assertThrows(IOException.class, () -> ZipFileUtils.extractZipFile(zip, outDir, limits));

		assertTrue(e.getMessage().startsWith("Compression ratio"), e.getMessage());
		assertEmpty(out);
	}

	@Test
	void ratioCheckIsOffByDefault() throws IOException {
		File zip = zip(Map.of("zeros.bin", new byte[5 * MB]));
		Path out = Files.createDirectory(tempDir.resolve("out"));

		ZipFileUtils.extractFilesFromZipToOneFolder(zip, out.toString());

		assertEquals(5L * MB, Files.size(out.resolve("zeros.bin")));
	}

	@Test
	void rejectsZipSlip() throws IOException {
		File zip = zip(Map.of("../evil.txt", "x".getBytes()));
		Path out = Files.createDirectory(tempDir.resolve("out"));

		String outDir = out.toString();
		IOException e = assertThrows(IOException.class, () -> ZipFileUtils.extractZipFile(zip, outDir));

		assertTrue(e.getMessage().startsWith("Entry is outside of the target directory"), e.getMessage());
		assertFalse(Files.exists(tempDir.resolve("evil.txt")));
	}

	@Test
	void neverWritesThroughASymlinkInTheOutputFolder() throws IOException {
		Path outside = Files.writeString(tempDir.resolve("outside.txt"), "untouched");
		Path out = Files.createDirectory(tempDir.resolve("out"));
		Path link;
		try {
			link = Files.createSymbolicLink(out.resolve("link.txt"), outside);
		} catch (UnsupportedOperationException | IOException e) {
			Assumptions.abort("Symbolic links are not supported here: " + e);
			return;
		}
		File zip = zip(Map.of("link.txt", "overwritten".getBytes()));
		String outDir = out.toString();

		IOException e = assertThrows(IOException.class, () -> ZipFileUtils.extractZipFile(zip, outDir));

		assertTrue(e.getMessage().startsWith("Entry is outside of the target directory"), e.getMessage());
		assertEquals("untouched", Files.readString(outside));
		assertTrue(Files.isSymbolicLink(link), "The link that was already there is kept");
	}

	@Test
	void checkPassesAZipWithinLimits() throws IOException {
		File zip = zip(Map.of("root/a.txt", new byte[600], "root/b.txt", "b".getBytes()));
		ZipExtractionLimits limits = new ZipExtractionLimits(1000, 10, 100);

		assertDoesNotThrow(() -> ZipFileUtils.checkWithinLimits(zip, limits));
	}

	@Test
	void checkRejectsTotalOverLimit() throws IOException {
		File zip = zip(Map.of("a.txt", new byte[600], "b.txt", new byte[600]));

		ZipExtractionLimits limits = new ZipExtractionLimits(1000, 10, 0);
		IOException e = assertThrows(IOException.class, () -> ZipFileUtils.checkWithinLimits(zip, limits));

		assertTrue(e.getMessage().startsWith("Total uncompressed size exceeds limit."), e.getMessage());
	}

	@Test
	void checkRejectsTooManyEntries() throws IOException {
		File zip = zip(Map.of("a.txt", "a".getBytes(), "b.txt", "b".getBytes(), "c.txt", "c".getBytes()));

		ZipExtractionLimits limits = new ZipExtractionLimits(1000, 2, 0);
		IOException e = assertThrows(IOException.class, () -> ZipFileUtils.checkWithinLimits(zip, limits));

		assertTrue(e.getMessage().startsWith("Too many entries"), e.getMessage());
	}

	@Test
	void checkRejectsHighCompressionRatio() throws IOException {
		File zip = zip(Map.of("zeros.bin", new byte[5 * MB]));

		ZipExtractionLimits limits = new ZipExtractionLimits(100L * MB, 10, 100);
		IOException e = assertThrows(IOException.class, () -> ZipFileUtils.checkWithinLimits(zip, limits));

		assertTrue(e.getMessage().startsWith("Compression ratio"), e.getMessage());
	}

	@Test
	void checkRejectsAnEntryLargerThanItsHeader() throws IOException {
		File zip = zip(Map.of("a.txt", new byte[5000]));
		setDeclaredSize(zip, "a.txt", 10);

		ZipExtractionLimits limits = new ZipExtractionLimits(1000, 10, 0);
		IOException e = assertThrows(IOException.class, () -> ZipFileUtils.checkWithinLimits(zip, limits));

		assertTrue(e.getMessage().contains("larger than its declared size"), e.getMessage());
	}

	@Test
	void checkRejectsAnEntryHiddenFromTheCentralDirectory() throws IOException {
		// The large entry is only in the local headers at the front, which ZipInputStream reads.
		// The central directory at the end lists only the small entry, so ZipFile sees just that.
		byte[] hidden = Files.readAllBytes(zip(Map.of("hidden.bin", new byte[2 * MB])).toPath());
		byte[] visible = Files.readAllBytes(zip(Map.of("visible.txt", "v".getBytes())).toPath());
		File zip = tempDir.resolve("crafted.zip").toFile();
		try (FileOutputStream out = new FileOutputStream(zip)) {
			out.write(hidden);
			out.write(visible);
		}
		ZipExtractionLimits limits = new ZipExtractionLimits(MB, 10, 0);
		Path out = Files.createDirectory(tempDir.resolve("out"));
		ZipFileUtils.extractFilesFromZipToOneFolder(zip, out.toString(), limits);
		assertTrue(Files.exists(out.resolve("visible.txt")), "ZipFile sees only the entry in the central directory");

		IOException e = assertThrows(IOException.class, () -> ZipFileUtils.checkWithinLimits(zip, limits));

		assertTrue(e.getMessage().startsWith("Total uncompressed size exceeds limit."), e.getMessage());
	}

	@Test
	void flatteningNamesThatDifferOnlyInCaseNeverInterleavesTheirContent() throws IOException {
		Path probe = Files.createDirectory(tempDir.resolve("probe"));
		Files.createFile(probe.resolve("x"));
		boolean caseInsensitive = Files.exists(probe.resolve("X"));
		for (int attempt = 0; attempt < 5; attempt++) {
			Map<String, byte[]> entries = new LinkedHashMap<>();
			entries.put("dirA/Readme.txt", "A".repeat(4 * MB).getBytes());
			entries.put("dirB/README.txt", "B".repeat(1000).getBytes());
			File zip = zip(entries);
			Path out = Files.createDirectory(tempDir.resolve("out" + attempt));

			ZipFileUtils.extractFilesFromZipToOneFolder(zip, out.toString());

			if (caseInsensitive) {
				// One file on disk; the last entry in the zip wins, whole.
				try (Stream<Path> files = Files.list(out)) {
					assertEquals(1, files.count());
				}
				assertEquals("B".repeat(1000), Files.readString(out.resolve("README.txt")));
			} else {
				assertEquals("A".repeat(4 * MB), Files.readString(out.resolve("Readme.txt")));
				assertEquals("B".repeat(1000), Files.readString(out.resolve("README.txt")));
			}
		}
	}

	@Test
	void failureAmongManyParallelEntriesCleansUpEverythingItCreated() throws IOException {
		Map<String, byte[]> entries = new LinkedHashMap<>();
		for (int i = 0; i < 40; i++) {
			entries.put("root/d" + i + "/f.bin", new byte[256 * 1024]);
			if (i == 20) {
				entries.put("root/liar.bin", new byte[4 * MB]);
			}
		}
		File zip = zip(entries);
		setDeclaredSize(zip, "root/liar.bin", 1000);
		Path out = Files.createDirectory(tempDir.resolve("out"));
		Path existing = Files.writeString(out.resolve("existing.txt"), "keep");

		String outDir = out.toString();
		assertThrows(IOException.class, () -> ZipFileUtils.extractZipFile(zip, outDir));

		try (Stream<Path> files = Files.walk(out)) {
			assertEquals(List.of(out, existing), files.sorted().toList());
		}
	}

	@Test
	void limitsRejectNonPositiveValues() {
		assertThrows(IllegalArgumentException.class, () -> new ZipExtractionLimits(0, 10, 0));
		assertThrows(IllegalArgumentException.class, () -> new ZipExtractionLimits(-1, 10, 0));
		assertThrows(IllegalArgumentException.class, () -> new ZipExtractionLimits(1000, 0, 0));
		assertThrows(IllegalArgumentException.class, () -> new ZipExtractionLimits(1000, -1, 0));
		assertThrows(IllegalArgumentException.class, () -> new ZipExtractionLimits(1000, 10, Double.NaN));
	}

	@Test
	void rejectsCompressedSizesThatClaimMoreThanTheFileHolds() throws IOException {
		// An inflated compressed size would hide a high compression ratio from the ratio check.
		File zip = zip(Map.of("zeros.bin", new byte[5 * MB]));
		setDeclaredCompressedSize(zip, "zeros.bin", 1_000_000_000);
		Path out = Files.createDirectory(tempDir.resolve("out"));
		ZipExtractionLimits limits = new ZipExtractionLimits(100L * MB, 10, 100);

		String outDir = out.toString();
		IOException e = assertThrows(IOException.class, () -> ZipFileUtils.extractZipFile(zip, outDir, limits));
		assertTrue(e.getMessage().contains("compressed sizes"), e.getMessage());
		assertEmpty(out);

		e = assertThrows(IOException.class, () -> ZipFileUtils.checkWithinLimits(zip, limits));
		assertTrue(e.getMessage().contains("compressed sizes"), e.getMessage());
	}

	@Test
	void checkDoesNotOverstateTheRatioOfAnEntryThatFollowsAnother() throws IOException {
		// ZipInputStream reads ahead, so part of the second entry is read while the first is still being read.
		for (int firstSize = 0; firstSize < 512; firstSize += 37) {
			Map<String, byte[]> entries = new LinkedHashMap<>();
			byte[] first = new byte[firstSize];
			for (int i = 0; i < firstSize; i++) {
				first[i] = (byte) (i * 131 + (i >> 3) * 17);
			}
			entries.put("first.bin", first);
			entries.put("zeros.bin", new byte[2 * MB]);
			File zip = zip(entries);
			double actualRatio;
			try (ZipFile zipFile = new ZipFile(zip)) {
				ZipEntry zeros = zipFile.getEntry("zeros.bin");
				actualRatio = (double) zeros.getSize() / zeros.getCompressedSize();
			}
			ZipExtractionLimits limits = new ZipExtractionLimits(100L * MB, 10, actualRatio * 1.05);

			int size = firstSize;
			assertDoesNotThrow(() -> ZipFileUtils.checkWithinLimits(zip, limits), () -> "first entry of " + size + " bytes");
		}
	}

	private File zip(Map<String, byte[]> entries) throws IOException {
		File zip = Files.createTempFile(tempDir, "test", ".zip").toFile();
		try (ZipOutputStream out = new ZipOutputStream(new FileOutputStream(zip))) {
			for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
				out.putNextEntry(new ZipEntry(entry.getKey()));
				out.write(entry.getValue());
				out.closeEntry();
			}
		}
		return zip;
	}

	// Rewrites the uncompressed size in the central directory, which is what ZipFile reports.
	private static void setDeclaredSize(File zip, String entryName, int declaredSize) throws IOException {
		rewriteCentralDirectoryInt(zip, entryName, 24, declaredSize);
	}

	private static void rewriteCentralDirectoryInt(File zip, String entryName, int fieldOffset, int value) throws IOException {
		byte[] bytes = Files.readAllBytes(zip.toPath());
		ByteBuffer buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
		byte[] name = entryName.getBytes(StandardCharsets.UTF_8);
		for (int i = 0; i + 46 < bytes.length; i++) {
			if (buffer.getInt(i) == 0x02014b50 && buffer.getShort(i + 28) == name.length
					&& new String(bytes, i + 46, name.length, StandardCharsets.UTF_8).equals(entryName)) {
				buffer.putInt(i + fieldOffset, value);
				Files.write(zip.toPath(), bytes);
				return;
			}
		}
		throw new IllegalStateException("Entry not found in central directory: " + entryName);
	}

	// Rewrites the compressed size in the central directory, which is what ZipFile reports.
	private static void setDeclaredCompressedSize(File zip, String entryName, int declaredSize) throws IOException {
		rewriteCentralDirectoryInt(zip, entryName, 20, declaredSize);
	}

	private static void assertEmpty(Path dir) throws IOException {
		try (Stream<Path> files = Files.list(dir)) {
			assertEquals(0, files.count());
		}
	}
}
