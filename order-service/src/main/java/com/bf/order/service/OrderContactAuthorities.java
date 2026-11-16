package com.bf.order.service;

import com.bf.order.context.*;
import com.bf.order.domain.OrderFailure;
import com.bf.order.security.OrderScope;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Collection is disabled unless an actual cleanup roster is provisioned for that branch. */
@Component
public class OrderContactAuthorities {
    private final List<OrderScope> scopes;
    public OrderContactAuthorities(OrderJobExecutor jobs,
            @Value("${order.contact-cleanup.authorities:${order.outbox.authorities:}}") String authorities){
        scopes=Arrays.stream(authorities.split(",")).map(String::trim).filter(s->!s.isEmpty()).map(s->{
            String[] p=s.split(":",-1);
            if(p.length!=4)throw new IllegalArgumentException("Invalid contact cleanup authority");
            var scope=new OrderScope(OrderScope.uuid(p[0]),OrderScope.uuid(p[1]),OrderScope.uuid(p[2]),OrderScope.Role.valueOf(p[3]));
            jobs.execute(scope,()->null);return scope;
        }).toList();
    }
    public List<OrderScope> scopes(){return scopes;}
    public void requireBranch(){
        var current=OrderScopeContext.require();
        if(scopes.stream().noneMatch(current::sameBranch))throw new OrderFailure(503,"CONTACT_CLEANUP_NOT_CONFIGURED");
    }
}
