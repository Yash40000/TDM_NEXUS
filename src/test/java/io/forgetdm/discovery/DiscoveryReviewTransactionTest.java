package io.forgetdm.discovery;

import io.forgetdm.audit.AuditService;
import io.forgetdm.datasource.DataSourceService;
import jakarta.persistence.EntityManagerFactory;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.*;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.orm.jpa.*;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.*;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import javax.sql.DataSource;
import java.io.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

@SpringJUnitConfig(DiscoveryReviewTransactionTest.Config.class)
class DiscoveryReviewTransactionTest {
    @Autowired ClassificationRepository repo;
    @Autowired PlatformTransactionManager transactions;
    @Test void laterFailureRollsBackEarlierDecisionsAndReviewAudit()throws Exception {
        repo.deleteAll();
        for(String column:List.of("first","second")) {
            var e=new ClassificationEntity();e.setDataSourceId(7L);e.setSchemaName("demo");e.setTableName("people");
            e.setColumnName(column);e.setPiiType("EMAIL");e.setDataType("VARCHAR");repo.saveAndFlush(e);
        }
        var discovery=mock(DiscoveryService.class);var audit=mock(AuditService.class);
        when(discovery.piiTypeCatalog()).thenReturn(List.of("EMAIL"));
        when(discovery.updateClassification(anyLong(),anyString(),nullable(String.class),nullable(String.class),nullable(String.class))).thenAnswer(inv->{
            var e=repo.findById(inv.getArgument(0)).orElseThrow();
            if(e.getColumnName().equals("second"))throw new IllegalStateException("injected failure");
            e.setStatus(inv.getArgument(1));return repo.save(e);
        });
        var service=new DiscoveryReviewWorkbookService(repo,discovery,mock(DataSourceService.class),audit);
        byte[] exported=Base64.getDecoder().decode(service.export(7L,"demo",repo.findAll().stream().map(ClassificationEntity::getId).toList()).contentBase64());
        byte[] bytes;
        try(var book=new XSSFWorkbook(new ByteArrayInputStream(exported));var out=new ByteArrayOutputStream()) {
            book.getSheet("PII review").getRow(1).getCell(11).setCellValue("PII");
            book.getSheet("PII review").getRow(2).getCell(11).setCellValue("PII");book.write(out);bytes=out.toByteArray();
        }
        var preview=service.importWorkbook(7L,"demo",bytes,false,null);
        assertThrows(IllegalStateException.class,()->new TransactionTemplate(transactions).execute(status->service.importWorkbook(7L,"demo",bytes,true,preview.digest())));
        assertTrue(repo.findAll().stream().allMatch(e->e.getStatus().equals("SUGGESTED")&&e.getReviewedAt()==null));
        verify(audit,never()).log(anyString(),eq("DISCOVERY_REVIEW_IMPORTED"),anyString());
        verify(audit,never()).log(anyString(),eq("DISCOVERY_REVIEW_ROW_APPLIED"),anyString());
        var old=repo.findAll().get(0);var current=repo.findById(old.getId()).orElseThrow();
        current.setStatus("APPROVED");repo.saveAndFlush(current);
        old.setStatus("REJECTED");assertThrows(org.springframework.dao.OptimisticLockingFailureException.class,()->repo.saveAndFlush(old));
    }
    @Configuration @EnableTransactionManagement
    @EnableJpaRepositories(basePackageClasses=ClassificationRepository.class)
    static class Config {
        @Bean DataSource dataSource(){return new DriverManagerDataSource("jdbc:h2:mem:pii-review;MODE=PostgreSQL;DB_CLOSE_DELAY=-1","sa","");}
        @Bean LocalContainerEntityManagerFactoryBean entityManagerFactory(DataSource ds){
            var f=new LocalContainerEntityManagerFactoryBean();f.setDataSource(ds);f.setPackagesToScan("io.forgetdm.discovery");
            f.setJpaVendorAdapter(new HibernateJpaVendorAdapter());f.setJpaPropertyMap(Map.of("hibernate.hbm2ddl.auto","create-drop"));return f;
        }
        @Bean PlatformTransactionManager transactionManager(EntityManagerFactory f){return new JpaTransactionManager(f);}
    }
}
