package org.snomed.module.storage;

import org.ihtsdo.otf.exception.ScriptException;
import org.junit.jupiter.api.Test;
import org.snomed.module.storage.MetadataDiscrepancy.Type;
import org.snomed.otf.script.utils.FileUtils;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

class CheckModuleMetadataIntegrationTest extends IntegrationTest {
	private static final String EDITION_ZIP = "test-rf2-edition.zip";
	private static final String DEV = "dev";
	private static final String INT = "INT";
	private static final String MODULE = "12345";
	private static final String ET = "20240101";
	private static final String EDITION_LOCATION = "dev/INT_12345/20240101";
	private static final String XX = "XX";
	private static final String EXTENSION_MODULE = "3182250003";
	private static final String EXTENSION_ET = "20240105";

	@Test
	void checkMetadata_ShouldFindNothing_WhenPackageUploadedPublishedWithMD5File() throws ScriptException, IOException, ModuleStorageCoordinatorException {
		// given
		File rf2Package = getLocalFile(EDITION_ZIP);
		moduleStorageCoordinatorDev.upload(INT, MODULE, ET, rf2Package, givenMD5File(rf2Package), true);

		// when
		List<MetadataDiscrepancy> result = moduleStorageCoordinatorDev.checkMetadata(DEV, INT, MODULE, ET);

		// then
		assertTrue(result.isEmpty(), result.toString());
	}

	@Test
	void checkMetadata_ShouldReportNotPublishedAndMissingMD5File_WhenUploadedUnpublishedWithoutMD5File() throws ScriptException, IOException, ModuleStorageCoordinatorException {
		// given
		moduleStorageCoordinatorDev.upload(INT, MODULE, ET, getLocalFile(EDITION_ZIP), false);

		// when
		List<MetadataDiscrepancy> result = moduleStorageCoordinatorDev.checkMetadata(DEV, INT, MODULE, ET);

		// then
		assertEquals(Set.of(Type.NOT_PUBLISHED, Type.MD5_FILE_MISSING), typesOf(result));
	}

	@Test
	void checkMetadata_ShouldReportCodeSystemMismatch_WhenPackageInWrongCodeSystemFolder() throws ScriptException, IOException, ModuleStorageCoordinatorException {
		// given
		moduleStorageCoordinatorDev.upload(INT, MODULE, ET, getLocalFile(EDITION_ZIP), true);
		resourceManager.copyResource(EDITION_LOCATION + "/metadata.json", "dev/GP_12345/20240101/metadata.json");
		resourceManager.copyResource(EDITION_LOCATION + "/" + EDITION_ZIP, "dev/GP_12345/20240101/" + EDITION_ZIP);

		// when
		List<MetadataDiscrepancy> result = moduleStorageCoordinatorDev.checkMetadata(DEV, "GP", MODULE, ET);

		// then
		assertEquals(Set.of(Type.CODE_SYSTEM_MISMATCH, Type.MD5_FILE_MISSING), typesOf(result));
	}

	@Test
	void checkMetadata_ShouldReportMD5Mismatches_WhenRecordedMD5sWrong() throws ScriptException, IOException, ModuleStorageCoordinatorException {
		// given
		File rf2Package = getLocalFile(EDITION_ZIP);
		moduleStorageCoordinatorDev.upload(INT, MODULE, ET, rf2Package, givenMD5File(rf2Package, "0123456789abcdef0123456789abcdef"), true);
		ModuleMetadata metadata = moduleStorageCoordinatorDev.getMetadata(INT, MODULE, ET, false);
		metadata.setFileMD5("fedcba9876543210fedcba9876543210");
		givenMetadata(EDITION_LOCATION, metadata);

		// when
		List<MetadataDiscrepancy> result = moduleStorageCoordinatorDev.checkMetadata(DEV, INT, MODULE, ET);

		// then
		assertEquals(Set.of(Type.MD5_MISMATCH, Type.MD5_FILE_MISMATCH), typesOf(result));
	}

	@Test
	void checkMetadata_ShouldReportUnexpectedFile_WhenStrayFileInFolder() throws ScriptException, IOException, ModuleStorageCoordinatorException {
		// given
		File rf2Package = getLocalFile(EDITION_ZIP);
		moduleStorageCoordinatorDev.upload(INT, MODULE, ET, rf2Package, givenMD5File(rf2Package), true);
		givenFile(EDITION_LOCATION + "/stray.txt");
		givenFile(EDITION_LOCATION + "/deliverables/readme.txt");

		// when
		List<MetadataDiscrepancy> result = moduleStorageCoordinatorDev.checkMetadata(DEV, INT, MODULE, ET);

		// then
		assertEquals(1, result.size(), result.toString());
		assertEquals(Type.UNEXPECTED_FILE, result.get(0).getType());
		assertEquals("stray.txt", result.get(0).getDetail());
	}

	@Test
	void checkMetadata_ShouldReportMissingMetadata_WhenOnlyPackagePresent() throws ScriptException, IOException, ModuleStorageCoordinatorException {
		// given
		File rf2Package = getLocalFile(EDITION_ZIP);
		try (InputStream inputStream = new FileInputStream(rf2Package)) {
			resourceManager.writeResource(EDITION_LOCATION + "/" + EDITION_ZIP, inputStream);
		}

		// when
		List<MetadataDiscrepancy> result = moduleStorageCoordinatorDev.checkMetadata(DEV, INT, MODULE, ET);

		// then
		assertEquals(Set.of(Type.METADATA_MISSING), typesOf(result));
	}

	@Test
	void checkMetadata_ShouldFindNoDependencyDiscrepancies_WhenExtensionUploaded() throws ScriptException, IOException, ModuleStorageCoordinatorException {
		// given
		givenProdDependencies();
		File rf2Package = getLocalFile("test-rf2-extension.zip");
		moduleStorageCoordinatorDev.upload(XX, EXTENSION_MODULE, EXTENSION_ET, rf2Package, givenMD5File(rf2Package), true);

		// when
		List<MetadataDiscrepancy> result = moduleStorageCoordinatorDev.checkMetadata(DEV, XX, EXTENSION_MODULE, EXTENSION_ET);

		// then
		assertTrue(result.isEmpty(), result.toString());
	}

	@Test
	void checkMetadata_ShouldReportMissingDependencies_WhenNoneRecorded() throws ScriptException, IOException, ModuleStorageCoordinatorException {
		// given
		givenProdDependencies();
		File rf2Package = getLocalFile("test-rf2-extension.zip");
		moduleStorageCoordinatorDev.upload(XX, EXTENSION_MODULE, EXTENSION_ET, rf2Package, givenMD5File(rf2Package), true);
		ModuleMetadata metadata = moduleStorageCoordinatorDev.getMetadata(XX, EXTENSION_MODULE, EXTENSION_ET, false);
		metadata.setDependencies(new ArrayList<>());
		givenMetadata("dev/XX_3182250003/20240105", metadata);

		// when
		List<MetadataDiscrepancy> result = moduleStorageCoordinatorDev.checkMetadata(DEV, XX, EXTENSION_MODULE, EXTENSION_ET);

		// then
		assertFalse(result.isEmpty());
		assertEquals(Set.of(Type.DEPENDENCY_MISSING), typesOf(result));
	}

	@Test
	void checkMetadata_ShouldCheckEveryPackage_WhenGivenDirectory() throws ScriptException, IOException, ModuleStorageCoordinatorException {
		// given
		File rf2Package = getLocalFile(EDITION_ZIP);
		moduleStorageCoordinatorDev.upload(INT, MODULE, ET, rf2Package, givenMD5File(rf2Package), true);
		moduleStorageCoordinatorDev.upload(INT, MODULE, "20240201", rf2Package, false);

		// when
		Map<String, List<MetadataDiscrepancy>> result = moduleStorageCoordinatorDev.checkMetadata(DEV);

		// then
		assertEquals(Set.of(EDITION_LOCATION, "dev/INT_12345/20240201"), result.keySet());
		assertTrue(result.get(EDITION_LOCATION).isEmpty());
		assertEquals(Set.of(Type.NOT_PUBLISHED, Type.MD5_FILE_MISSING), typesOf(result.get("dev/INT_12345/20240201")));
	}

	@Test
	void checkMetadata_ShouldCheckOnlyMatchingPackages_WhenGivenLocationFilter() throws ScriptException, IOException, ModuleStorageCoordinatorException {
		// given
		File rf2Package = getLocalFile(EDITION_ZIP);
		moduleStorageCoordinatorDev.upload(INT, MODULE, ET, rf2Package, false);
		moduleStorageCoordinatorDev.upload("GP", MODULE, ET, rf2Package, false);

		// when
		Map<String, List<MetadataDiscrepancy>> result = moduleStorageCoordinatorDev.checkMetadata(DEV, Pattern.compile("/GP_"));

		// then
		assertEquals(Set.of("dev/GP_12345/20240101"), result.keySet());
	}

	@Test
	void checkMetadata_ShouldThrow_WhenDirectoryNotRead() {
		assertThrows(ModuleStorageCoordinatorException.InvalidArgumentsException.class,
				() -> moduleStorageCoordinatorDev.checkMetadata("uat"));
	}

	private void givenProdDependencies() throws ScriptException, ModuleStorageCoordinatorException, IOException {
		moduleStorageCoordinatorProd.upload(INT, "900000000000012004", ET, getLocalFile(EDITION_ZIP), true);
		moduleStorageCoordinatorProd.upload("YY", "3191250003", "20240103", getLocalFile("test-rf2-common.zip"), true);
	}

	private Set<Type> typesOf(List<MetadataDiscrepancy> discrepancies) {
		Set<Type> types = EnumSet.noneOf(Type.class);
		discrepancies.forEach(d -> types.add(d.getType()));
		return types;
	}

	private File givenMD5File(File rf2Package) throws IOException, ScriptException {
		return givenMD5File(rf2Package, FileUtils.getMD5(rf2Package).orElseThrow());
	}

	private File givenMD5File(File rf2Package, String md5) throws IOException {
		File md5File = new File(Files.createTempDirectory("md5-").toFile(), rf2Package.getName() + ".md5");
		Files.writeString(md5File.toPath(), md5, StandardCharsets.UTF_8);
		return md5File;
	}

	private void givenMetadata(String location, ModuleMetadata metadata) throws ScriptException, IOException {
		File file = FileUtils.doCreateTempFile("metadata.json");
		FileUtils.writeToFile(file, metadata);
		try (InputStream inputStream = new FileInputStream(file)) {
			resourceManager.writeResource(location + "/metadata.json", inputStream);
		}
	}

	private void givenFile(String resourcePath) throws IOException {
		try (InputStream inputStream = new ByteArrayInputStream("x".getBytes(StandardCharsets.UTF_8))) {
			resourceManager.writeResource(resourcePath, inputStream);
		}
	}

	private File getLocalFile(String fileName) throws IOException {
		Resource[] resources = new PathMatchingResourcePatternResolver().getResources("classpath*:" + fileName);
		return resources[0].getFile();
	}
}
