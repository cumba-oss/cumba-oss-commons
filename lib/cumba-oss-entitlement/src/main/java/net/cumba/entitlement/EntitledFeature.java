package net.cumba.entitlement;

import java.util.List;

/**
 * The feature names a component asks {@link Entitlements} about. Each is the string a
 * distribution's provider is asked with; they never change once published.
 */
public final class EntitledFeature
{

    /** Reading SAS data sets ({@code .sas7bdat}) and SAS format catalogs. */
    public static final String SAS7BDAT = "sas7bdat";

    /** SAS transport files ({@code .xpt}). */
    public static final String XPT = "xpt";

    /** Apache Parquet. */
    public static final String PARQUET = "parquet";

    /** CDISC Dataset-JSON. */
    public static final String DATASET_JSON = "dataset-json";

    /** R data files. */
    public static final String RDATA = "rdata";

    /** Excel workbooks. */
    public static final String XLSX = "xlsx";

    /** Comma-separated values. */
    public static final String CSV = "csv";

    /** The coreJ conformance check, and reading CORE-format reports. */
    public static final String CORE = "core";

    /** Reading P21-format validation reports. */
    public static final String P21 = "p21";

    /** The Define-XML check and define.xml creation in export and conversion. */
    public static final String DEFINE = "define";

    /** The CDISC Library: its tables and seeding the metadata store. */
    public static final String CDISC_LIBRARY = "cdisc-library";

    /** OpenStudyBuilder. */
    public static final String OSB = "osb";

    /** The AI assistant. */
    public static final String AI = "ai";

    /** SQL queries over open libraries. */
    public static final String SQL = "sql";

    /** Connecting to a remote data table manager. */
    public static final String REMOTE_MANAGER = "remote-manager";

    /** Writing data in any format (each writer also needs its format). */
    public static final String EXPORT = "export";

    /** Connecting to a database. */
    public static final String DATABASE = "database";

    /** The Databricks Unity Catalog. */
    public static final String DATABRICKS = "databricks";

    /** The CDT text table format. */
    public static final String CDT = "cdt";

    /** R environments as libraries (their data frames as tables). */
    public static final String R = "r";

    /** Python environments as libraries (their pandas data frames as tables). */
    public static final String PYTHON = "python";

    /** Running the cumba file server. */
    public static final String FILE_SERVER = "file-server";

    /** Mounting a file server's roots as a drive. */
    public static final String FILE_MOUNT = "file-mount";

    /** SAS environments as libraries (their data sets as tables), through the SAS server. */
    public static final String SAS = "sas";

    private EntitledFeature()
    {
    }


    /**
     * Returns all 24 feature names, in declaration order.
     *
     * @return the names, an immutable list.
     */
    public static List<String> all()
    {
        return List.of(SAS7BDAT, XPT, PARQUET, DATASET_JSON, RDATA, XLSX, CSV, CORE, P21, DEFINE,
                CDISC_LIBRARY, OSB, AI, SQL, REMOTE_MANAGER, EXPORT, DATABASE, DATABRICKS, CDT, R,
                PYTHON, FILE_SERVER, FILE_MOUNT, SAS);
    }
}
