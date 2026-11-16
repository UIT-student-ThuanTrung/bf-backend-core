package com.bf.order.service;

import com.bf.order.context.OrderJobExecutor;
import com.bf.order.security.OrderScope;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class OrderContactCleanup {
    private final OrderContactService contacts;
    private final OrderJobExecutor jobs;
    private final List<OrderScope> scopes;
    public OrderContactCleanup(OrderContactService contacts,OrderJobExecutor jobs,OrderContactAuthorities authorities){
        this.contacts=contacts;this.jobs=jobs;
        scopes=authorities.scopes();
    }
    @Scheduled(fixedDelayString="${order.contact-cleanup.poll-ms:60000}")
    public void poll(){
        for(var scope:scopes)jobs.execute(scope,()->contacts.purgeExpired());
    }
}
