package io.forgetdm;

import org.junit.jupiter.api.Test;
import java.io.DataInputStream;
import java.sql.Driver;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

/** Runs on each supported JVM; loads drivers without opening any external connection. */
class JavaRuntimeCompatibilityTest {
    @Test void bytecodeRemainsUsableOnJava21EvenWhenBuiltWithJava25() throws Exception {
        try(var input=new DataInputStream(ForgeTdmApplication.class.getResourceAsStream("ForgeTdmApplication.class"))){
            assertEquals(0xCAFEBABE,input.readInt());input.readUnsignedShort();
            assertTrue(input.readUnsignedShort()<=61,"Keep the Java 17 bytecode floor; do not emit Java 25-only classes");
        }
    }
    @Test void registeredDatabaseDriversLoadOnThisRuntime() throws Exception {
        for(String name:List.of("org.postgresql.Driver","com.mysql.cj.jdbc.Driver","org.mariadb.jdbc.Driver",
            "org.h2.Driver","com.ibm.db2.jcc.DB2Driver","oracle.jdbc.OracleDriver","com.microsoft.sqlserver.jdbc.SQLServerDriver")) {
            Object driver=Class.forName(name).getDeclaredConstructor().newInstance();
            assertInstanceOf(Driver.class,driver,name);
        }
    }
}
