package io.forgetdm.environment;

import io.forgetdm.audit.AuditService;
import io.forgetdm.common.ApiException;
import io.forgetdm.datasource.DataSourceService;
import io.forgetdm.security.AccessContext;
import io.forgetdm.security.AccessPrincipal;
import io.forgetdm.security.GovernedReferenceGuard;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.PreparedStatement;
import java.util.*;

/** Environment authorization supplements global RBAC; administrators do not bypass membership. */
@Service
public class EnvironmentService {
    public enum Action { READ, LOAD, DELETE, RESERVE, GENERATE, CLONE, EXTRACT, MANAGE }
    public record Member(String username, String role, Set<Action> actions) {}
    public record Route(String applicationKey, Long dataSourceId, String schemaName) {}
    public record SaveRequest(String name, String description, Integer maxEntitiesPerTask,
                              Integer maxReservationDays, Long defaultPolicyId, Boolean active,
                              Integer revision, List<Member> members, List<Route> connections) {}
    public record Environment(Long id, String name, String description, int maxEntitiesPerTask,
                              int maxReservationDays, Long defaultPolicyId, boolean active, int revision,
                              List<Member> members, List<Route> connections) {}
    private final JdbcTemplate jdbc;
    private final DataSourceService sources;
    private final GovernedReferenceGuard references;
    private final AuditService audit;
    private ManagedTargetIdentityService identities;
    @org.springframework.beans.factory.annotation.Autowired
    public void setIdentities(ManagedTargetIdentityService service){this.identities=service;}
    public EnvironmentService(JdbcTemplate jdbc, DataSourceService sources, GovernedReferenceGuard references, AuditService audit) {
        this.jdbc=jdbc; this.sources=sources; this.references=references; this.audit=audit;
    }
    static AccessPrincipal caller() {
        return AccessContext.current().orElseThrow(() -> ApiException.forbidden("An authenticated user is required"));
    }
    public List<Environment> list() {
        var p=caller(); requireGlobal(p, Action.READ);
        return jdbc.queryForList("SELECT environment_id FROM tdm_environment_members WHERE username=?", Long.class,
                p.username().toLowerCase(Locale.ROOT)).stream().map(this::get).toList();
    }
    public Environment get(Long id) {
        Environment e=read(id); checkMembership(e, caller(), Action.READ); return e;
    }
    public void authorizeRelease(Long id) {
        // Disabling new work must not prevent authorized users from releasing old reservations.
        checkMembership(read(id),caller(),Action.RESERVE);
    }
    public Environment authorize(Long id, Action action, long entities, Integer reservationHours) {
        Environment e=read(id); checkMembership(e, caller(), action);
        if (!e.active()) throw ApiException.conflict("Environment is disabled: " + e.name());
        if (entities < 1 || entities > e.maxEntitiesPerTask())
            throw ApiException.bad("Environment allows 1 to " + e.maxEntitiesPerTask() + " entities per task");
        if (reservationHours != null && (reservationHours < 1 || reservationHours > e.maxReservationDays()*24))
            throw ApiException.bad("Environment reservation limit is " + e.maxReservationDays() + " day(s)");
        for (Route r:e.connections()) sources.getTargetCapable(r.dataSourceId());
        if (e.defaultPolicyId()!=null) references.policy(e.defaultPolicyId());
        return e;
    }
    /** Legacy callers may omit an environment only for destinations not managed by an environment. */
    public Environment guardTargets(Long id, Action action, long count, Integer hours, List<Route> actual) {
        if (id == null) {
            for (Route r:actual) {
                if (r.dataSourceId()!=null && (identities!=null?identities.managed(r.dataSourceId()):jdbc.queryForObject("SELECT COUNT(*) FROM tdm_environment_connections WHERE data_source_id=?",
                        Long.class, r.dataSourceId()) > 0))
                    throw ApiException.bad("Choose an environment for this managed target connection");
            }
            return null;
        }
        Environment e=authorize(id,action,count,hours);
        for (Route r:actual) {
            if (e.connections().stream().noneMatch(allowed -> Objects.equals(allowed.dataSourceId(),r.dataSourceId())
                    && Objects.equals(allowed.schemaName(),r.schemaName())))
                throw ApiException.forbidden("Target connection/schema is not registered in environment " + e.name());
        }
        return e;
    }
    static void requireGlobal(AccessPrincipal p, Action a) {
        String permission=switch(a) {
            case READ -> "datascope.read";
            case LOAD, EXTRACT -> "provision.run";
            case GENERATE -> "synthetic.run";
            case RESERVE -> "reservation.manage";
            default -> "datascope.manage";
        };
        if (!p.hasPermission(permission)) throw ApiException.forbidden("Missing global permission: " + permission);
    }
    static void checkMembership(Environment e, AccessPrincipal p, Action a) {
        requireGlobal(p,a);
        Member m=e.members().stream().filter(x->x.username().equalsIgnoreCase(p.username())).findFirst()
                .orElseThrow(()->ApiException.forbidden("You are not a member of environment " + e.name()));
        if (a==Action.READ) return;
        if ("OWNER".equals(m.role())) return;
        if (a==Action.MANAGE || !m.actions().contains(a)) throw ApiException.forbidden("Environment role does not allow " + a);
    }
    @Transactional
    public Environment save(Long id, SaveRequest r) {
        var p=caller(); requireGlobal(p,Action.MANAGE);
        if (r==null || r.name()==null || r.name().isBlank() || r.name().length()>120) throw ApiException.bad("Environment name is required (up to 120 characters)");
        if (id!=null) checkMembership(read(id),p,Action.MANAGE);
        else if (!p.isAdmin()) throw ApiException.forbidden("A platform administrator creates environments");
        int quota=r.maxEntitiesPerTask()==null?1000:r.maxEntitiesPerTask();
        int days=r.maxReservationDays()==null?7:r.maxReservationDays();
        if(quota<1 || quota>500000 || days<1 || days>365) throw ApiException.bad("Quota must be 1–500000 entities and 1–365 reservation days");
        if(r.defaultPolicyId()!=null) references.policy(r.defaultPolicyId());
        List<Member> members=new ArrayList<>(r.members()==null?List.of():r.members());
        if(members.size()>200 || members.stream().anyMatch(Objects::isNull))throw ApiException.bad("Choose up to 200 valid environment members");
        if(r.description()!=null && r.description().length()>2000)throw ApiException.bad("Description is too long");
        if(id==null && members.stream().noneMatch(m->p.username().equalsIgnoreCase(m.username())))
            members.add(new Member(p.username(),"OWNER",Set.of()));
        if(members.stream().noneMatch(m->"OWNER".equals(m.role()))) throw ApiException.bad("Keep at least one environment owner");
        Set<String> users=new HashSet<>();
        for(Member m:members) {
            if(m.actions()!=null && m.actions().stream().anyMatch(Objects::isNull))throw ApiException.bad("Environment actions must not contain null values");
            if(m.username()==null || m.username().isBlank() || m.role()==null || !Set.of("OWNER","TESTER").contains(m.role())
                    || !users.add(m.username().trim().toLowerCase(Locale.ROOT))) throw ApiException.bad("Members need a unique username and OWNER/TESTER role");
            if(jdbc.queryForObject("SELECT COUNT(*) FROM forge_users WHERE LOWER(username)=? AND active=TRUE",Long.class,m.username().trim().toLowerCase(Locale.ROOT))!=1)
                throw ApiException.bad("Environment members must be active registered users");
            if("TESTER".equals(m.role()) && m.actions()!=null && m.actions().contains(Action.MANAGE)) throw ApiException.bad("Only owners manage an environment");
        }
        List<Route> routes=r.connections()==null?List.of():r.connections(); Set<String> applications=new HashSet<>();
        if(routes.size()>100 || routes.stream().anyMatch(Objects::isNull))throw ApiException.bad("Choose up to 100 application routes");
        for(Route route:routes) {
            if(route.applicationKey()==null || route.applicationKey().isBlank() || route.applicationKey().length()>200 || !applications.add(route.applicationKey())
                    || route.dataSourceId()==null || route.schemaName()==null || route.schemaName().length()>200 || !route.schemaName().matches("[A-Za-z_][A-Za-z0-9_$#]*"))
                throw ApiException.bad("Each application needs a unique key, target connection and explicit schema");
            var ds=sources.getTargetCapable(route.dataSourceId());
            if("PROD".equalsIgnoreCase(ds.getEnvironment())) throw ApiException.forbidden("Production targets cannot be registered for test environment tasks");
        }
        if(id==null) {
            var keys=new GeneratedKeyHolder();
            jdbc.update(c->{ PreparedStatement s=c.prepareStatement("INSERT INTO tdm_environments(name,description,max_entities_per_task,max_reservation_days,default_policy_id,active,created_by) VALUES (?,?,?,?,?,?,?)",new String[]{"id"});
                s.setString(1,r.name().trim());s.setString(2,r.description());s.setInt(3,quota);s.setInt(4,days);s.setObject(5,r.defaultPolicyId());s.setBoolean(6,!Boolean.FALSE.equals(r.active()));s.setString(7,p.username());return s;},keys);
            id=keys.getKey().longValue();
        } else {
            int changed=jdbc.update("UPDATE tdm_environments SET name=?,description=?,max_entities_per_task=?,max_reservation_days=?,default_policy_id=?,active=?,revision=revision+1,updated_at=CURRENT_TIMESTAMP WHERE id=? AND revision=?",
                    r.name().trim(),r.description(),quota,days,r.defaultPolicyId(),!Boolean.FALSE.equals(r.active()),id,r.revision());
            if(changed!=1) throw ApiException.conflict("Environment changed; reload before saving");
            jdbc.update("DELETE FROM tdm_environment_members WHERE environment_id=?",id);
            jdbc.update("DELETE FROM tdm_environment_connections WHERE environment_id=?",id);
        }
        for(Member m:members) jdbc.update("INSERT INTO tdm_environment_members VALUES (?,?,?,?)",id,m.username().trim().toLowerCase(Locale.ROOT),m.role(),
                String.join(",",(m.actions()==null?Set.<Action>of():m.actions()).stream().map(Enum::name).sorted().toList()));
        for(Route route:routes) jdbc.update("INSERT INTO tdm_environment_connections VALUES (?,?,?,?)",id,route.applicationKey(),route.dataSourceId(),route.schemaName());
        audit.log(p.username(),"ENVIRONMENT_SAVED","environment="+id);
        return read(id);
    }
    private Environment read(Long id) {
        if(id==null) throw ApiException.bad("Environment ID is required");
        var rows=jdbc.queryForList("SELECT * FROM tdm_environments WHERE id=?",id);
        if(rows.isEmpty()) throw ApiException.notFound("Environment not found");
        var row=rows.get(0);
        List<Member> members=jdbc.query("SELECT username,role,actions FROM tdm_environment_members WHERE environment_id=? ORDER BY username",(rs,n)->{
            Set<Action> actions=EnumSet.noneOf(Action.class);for(String a:rs.getString(3).split(","))if(!a.isBlank())actions.add(Action.valueOf(a));
            return new Member(rs.getString(1),rs.getString(2),actions);},id);
        List<Route> routes=jdbc.query("SELECT application_key,data_source_id,schema_name FROM tdm_environment_connections WHERE environment_id=? ORDER BY application_key",
                (rs,n)->new Route(rs.getString(1),rs.getLong(2),rs.getString(3)),id);
        return new Environment(id,(String)row.get("name"),(String)row.get("description"),((Number)row.get("max_entities_per_task")).intValue(),
                ((Number)row.get("max_reservation_days")).intValue(),row.get("default_policy_id")==null?null:((Number)row.get("default_policy_id")).longValue(),
                (Boolean)row.get("active"),((Number)row.get("revision")).intValue(),members,routes);
    }
}
