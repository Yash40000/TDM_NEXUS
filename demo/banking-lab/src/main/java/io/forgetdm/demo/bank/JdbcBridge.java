package io.forgetdm.demo.bank;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.*;
import org.springframework.beans.factory.annotation.Value;
import org.h2.tools.Server;

@Configuration @ConditionalOnProperty(name="lab.jdbc-enabled",havingValue="true")
class JdbcBridge {
    @Bean(destroyMethod="stop") Server h2Server(BankStore initialized,@Value("${lab.jdbc-port}") int port) throws Exception {
        System.setProperty("h2.bindAddress","127.0.0.1");
        return Server.createTcpServer("-tcpPort",Integer.toString(port),"-baseDir",System.getProperty("user.dir")+"/data").start();
    }
}
