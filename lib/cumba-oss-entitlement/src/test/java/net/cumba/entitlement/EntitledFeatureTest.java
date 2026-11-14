package net.cumba.entitlement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.HashSet;
import java.util.List;
import org.junit.jupiter.api.Test;

class EntitledFeatureTest
{

    @Test
    void allNamesTheTwentyThreeFeaturesInDeclarationOrder()
    {
        assertEquals(List.of("sas7bdat", "xpt", "parquet", "dataset-json", "rdata", "xlsx", "csv",
                "core", "p21", "define", "cdisc-library", "osb", "ai", "sql", "remote-manager",
                "export", "database", "databricks", "cdt", "r", "python", "file-server",
                "file-mount"), EntitledFeature.all());
        assertEquals(23, new HashSet<>(EntitledFeature.all()).size());
    }


    @Test
    void theNewNamesAreStable()
    {
        assertEquals("database", EntitledFeature.DATABASE);
        assertEquals("databricks", EntitledFeature.DATABRICKS);
        assertEquals("cdt", EntitledFeature.CDT);
        assertEquals("r", EntitledFeature.R);
        assertEquals("python", EntitledFeature.PYTHON);
        assertEquals("file-server", EntitledFeature.FILE_SERVER);
        assertEquals("file-mount", EntitledFeature.FILE_MOUNT);
    }


    @Test
    void allIsImmutable()
    {
        List<String> all = EntitledFeature.all();
        assertThrows(UnsupportedOperationException.class, () -> all.add("x"));
    }
}
