package io.forgetdm.businessentity;
import io.forgetdm.common.ApiException;
import io.forgetdm.security.*;
import org.junit.jupiter.api.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import java.util.*;
import java.util.function.Supplier;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
class EntityParameterIndexServiceTest {
 JdbcTemplate jdbc;EntityParameterIndexService service;BusinessEntityCapsuleService capsules;BusinessEntityService entities;
 AccessPrincipal user=new AccessPrincipal(1L,"owner","Owner",Set.of(),Set.of("datascope.read","datascope.manage"));
 @BeforeEach void setup(){
  var ds=new DriverManagerDataSource("jdbc:h2:mem:idx"+UUID.randomUUID()+";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1","sa","");jdbc=new JdbcTemplate(ds);
  jdbc.execute("CREATE TABLE business_entities(id BIGINT PRIMARY KEY)");jdbc.update("INSERT INTO business_entities VALUES(1)");
  jdbc.execute("CREATE TABLE business_entity_members(id BIGINT PRIMARY KEY)");jdbc.update("INSERT INTO business_entity_members VALUES(10),(11)");
  jdbc.execute("CREATE TABLE be_entity_instances(id BIGINT PRIMARY KEY,current_version INTEGER,status VARCHAR(30))");jdbc.update("INSERT INTO be_entity_instances VALUES(100,1,'ACTIVE'),(101,1,'ACTIVE')");
  jdbc.execute("CREATE TABLE be_entity_watermarks(instance_id BIGINT,status VARCHAR(30))");
  jdbc.execute("CREATE TABLE classifications(data_source_id BIGINT,schema_name VARCHAR(100),table_name VARCHAR(100),column_name VARCHAR(100),status VARCHAR(30),pii_type VARCHAR(100))");
  new ResourceDatabasePopulator(new ClassPathResource("db/migration/V123__entity_parameter_index.sql")).execute(ds);
  entities=mock(BusinessEntityService.class);capsules=mock(BusinessEntityCapsuleService.class);
  var root=member(10L,"customers"); var child=member(11L,"accounts");var entity=new BusinessEntityDefinitionEntity();entity.setId(1L);
  when(entities.getDetail(1L)).thenReturn(new BusinessEntityService.BusinessEntityDetail(entity,List.of(root,child),null,Map.of()));
  var a=capsule(100L,"NY",2);var b=capsule(101L,"CA",1);when(capsules.detail(100L)).thenReturn(a);when(capsules.detail(101L)).thenReturn(b);when(capsules.list(1L)).thenReturn(List.of(a.instance(),b.instance()));
  service=new EntityParameterIndexService(jdbc,entities,capsules);
  as(()->service.configure(1L,List.of(new EntityParameterIndexService.Field(10L,"state","State",true),new EntityParameterIndexService.Field(11L,"status","Account status",true))));
  as(()->service.refresh(1L));
 }
 <T>T as(Supplier<T> work){return AccessContext.callAs(user,null,work);}
 BusinessEntityMemberEntity member(Long id,String table){var m=new BusinessEntityMemberEntity();m.setId(id);m.setDataSourceId(1L);m.setSchemaName("public");m.setTableName(table);m.setKeyColumns("id");return m;}
 BusinessEntityCapsuleService.CapsuleDetail capsule(Long id,String state,int accounts){var i=new BeEntityInstanceEntity();i.setId(id);i.setEntityId(1L);i.setCurrentVersion(1);var f=new BeEntityFragmentEntity();f.setMemberId(10L);f.setFragmentType("MASKED");f.setPayloadJson("[{\"state\":\""+state+"\"}]");var a=new BeEntityFragmentEntity();a.setMemberId(11L);a.setFragmentType("MASKED");a.setPayloadJson(accounts==2?"[{\"status\":\"ACTIVE\"},{\"status\":\"ACTIVE\"}]":"[{\"status\":\"ACTIVE\"}]");return new BusinessEntityCapsuleService.CapsuleDetail(i,List.of(f,a),List.of(),List.of(),List.of(),List.of());}
 EntityParameterIndexService.Selection selection(){return new EntityParameterIndexService.Selection(List.of(new EntityParameterIndexService.Condition(10L,"state","EQ","NY"),new EntityParameterIndexService.Condition(11L,"status","EQ","ACTIVE")),Map.of(11L,2));}
 @Test void selectionCombinesRootValueWithChildCardinality(){var result=as(()->service.select(1L,selection()));assertEquals(1,result.get("count"));assertEquals(Set.of(100L),result.get("instanceIds"));}
 @Test void staleVersionAndSourceDriftDoNotMatch(){jdbc.update("UPDATE be_entity_instances SET current_version=2 WHERE id=100");assertEquals(0,as(()->service.select(1L,selection())).get("count"));jdbc.update("UPDATE be_entity_instances SET current_version=1 WHERE id=100");jdbc.update("INSERT INTO be_entity_watermarks VALUES(100,'STALE')");assertEquals(0,as(()->service.select(1L,selection())).get("count"));}
 @Test void accessRevocationRemovesValuesAndCountsFromView(){when(capsules.detail(100L)).thenThrow(ApiException.forbidden("No access"));assertEquals(0,as(()->service.select(1L,selection())).get("count"));assertFalse(as(()->service.options(1L)).toString().contains("NY"));}
 @Test void discoveryFindingBlocksReadAndPurgesPreviouslyIndexedField(){jdbc.update("INSERT INTO classifications VALUES(1,'public','customers','state','SUGGESTED','ADDRESS')");assertThrows(ApiException.class,()->as(()->service.options(1L)));assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM be_parameter_values WHERE column_name='state'",Integer.class));}
 @Test void nonPiiReviewIsRequiredAndKeysAreForbidden(){assertThrows(ApiException.class,()->as(()->service.configure(1L,List.of(new EntityParameterIndexService.Field(10L,"state","State",false)))));assertThrows(ApiException.class,()->as(()->service.configure(1L,List.of(new EntityParameterIndexService.Field(10L,"id","Id",true)))));}
 @Test void filtersUseSavedIndexNotCapsuleRows(){var original=as(()->service.select(1L,selection()));when(capsules.detail(100L)).thenReturn(capsule(100L,"FL",0));assertEquals(original,as(()->service.select(1L,selection())));verify(capsules,never()).detailWithSync(anyLong());verify(capsules,never()).materialize(anyLong(),any());}
 @Test void configChangeDeletesOldValues(){as(()->service.configure(1L,List.of()));assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM be_parameter_values",Integer.class));}
 @Test void manualMaskingRuleAlsoPurgesIndex(){entities.getDetail(1L).members().get(0).setFieldRulesJson("[{\"column\":\"state\",\"executionAction\":\"MASK\"}]");assertThrows(ApiException.class,()->as(()->service.options(1L)));assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM be_parameter_values WHERE column_name='state'",Integer.class));}
 @Test void deletingMemberRemovesItsIndexedValues(){jdbc.update("DELETE FROM business_entity_members WHERE id=10");assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM be_parameter_values WHERE member_id=10",Integer.class));}
}
