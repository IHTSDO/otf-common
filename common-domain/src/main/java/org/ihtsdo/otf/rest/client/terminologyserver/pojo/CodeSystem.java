package org.ihtsdo.otf.rest.client.terminologyserver.pojo;

import com.google.gson.annotations.Expose;
import com.google.gson.annotations.SerializedName;

import java.util.Collection;
import java.util.Map;
import java.util.Set;

public class CodeSystem {

	@SerializedName("shortName")
	@Expose
	private String shortName;

	@SerializedName("name")
	@Expose
	private String name;

	@SerializedName("countryCode")
	@Expose
	private String countryCode;

	@SerializedName("countryName")
	@Expose
	private String countryName;

	@SerializedName("maintainerType")
	@Expose
	private String maintainerType;

	@SerializedName("branchPath")
	@Expose
	private String branchPath;

	@SerializedName("userRoles")
	@Expose
	private Set <String> userRoles;

	@SerializedName("modules")
	@Expose
	private Collection<ConceptMiniPojo> modules;

	@SerializedName("dependantVersionEffectiveTime")
	@Expose
	private Integer dependantVersionEffectiveTime;

	@SerializedName("latestVersion")
	@Expose
	private CodeSystemVersion latestVersion;

	@SerializedName("languages")
	@Expose
	private Map<String, String> languages;

	@SerializedName("legacyNamingConvention")
	@Expose
	private Boolean legacyNamingConvention;

	@SerializedName("packageType")
	@Expose
	private String packageType;

	public String getShortName() {
		return shortName;
	}

	public String getName() {
		return name;
	}

	public String getCountryCode() {
		return countryCode;
	}

	public String getCountryName() {
		return countryName;
	}

	public String getMaintainerType() {
		return maintainerType;
	}

	public String getBranchPath() {
		return branchPath;
	}

	public Set <String> getUserRoles() {
		return userRoles;
	}

	public void setUserRoles(Set<String> userRoles) {
		this.userRoles = userRoles;
	}

	public void setModules(Collection<ConceptMiniPojo> modules) {
		this.modules = modules;
	}

	public Collection<ConceptMiniPojo> getModules() {
		return modules;
	}

	public Integer getDependantVersionEffectiveTime() {
		return dependantVersionEffectiveTime;
	}

	public void setDependantVersionEffectiveTime(Integer dependantVersionEffectiveTime) {
		this.dependantVersionEffectiveTime = dependantVersionEffectiveTime;
	}

	public void setLatestVersion(CodeSystemVersion latestVersion) {
		this.latestVersion = latestVersion;
	}

	public CodeSystemVersion getLatestVersion() {
		return latestVersion;
	}

	public void setLanguages(Map<String, String> languages) {
		this.languages = languages;
	}

	public Map<String, String> getLanguages() {
		return languages;
	}

	/**
	 * Whether the code system's release packages and RF2 files use the legacy naming convention.
	 * Defaults to true when not set, so a code system keeps the legacy convention until it is explicitly switched over.
	 */
	public boolean isLegacyNamingConvention() {
		return legacyNamingConvention == null || legacyNamingConvention;
	}

	/**
	 * @param legacyNamingConvention true for the legacy naming convention, false for the current one, null for the default (legacy)
	 */
	public void setLegacyNamingConvention(Boolean legacyNamingConvention) {
		this.legacyNamingConvention = legacyNamingConvention;
	}

	/**
	 * @return the type of release package the code system is published in, as its name tag: {@code Edition},
	 * {@code Extension} or {@code Derivative}; null when not known
	 */
	public String getPackageType() {
		return packageType;
	}

	public void setPackageType(String packageType) {
		this.packageType = packageType;
	}
}
