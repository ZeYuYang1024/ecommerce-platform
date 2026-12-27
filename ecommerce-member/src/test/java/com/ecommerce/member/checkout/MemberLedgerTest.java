package com.ecommerce.member.checkout;

import com.baomidou.mybatisplus.spring.MybatisSqlSessionFactoryBean;
import com.ecommerce.common.checkout.CheckoutV2.*;
import com.ecommerce.member.client.OrderClient;
import com.ecommerce.member.service.MemberOrderPaymentService;
import com.ecommerce.member.service.impl.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;

import static com.ecommerce.common.checkout.CheckoutV2.identify;
import static org.junit.jupiter.api.Assertions.*;
import com.ecommerce.common.dto.OrderRefundedMessage;
import com.ecommerce.common.result.Result;
import com.ecommerce.member.client.CheckoutOrders;
import com.ecommerce.member.client.CheckoutPayments;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpServletRequest;
import static org.mockito.Mockito.*;

@EnabledIfEnvironmentVariable(named="MEMBER_DOCKER_PORT",matches="[0-9]+")
class MemberLedgerTest {
    @Configuration
    @EnableTransactionManagement
    @MapperScan("com.ecommerce.member.mapper")
    @Import({MemberOrderPaymentService.class,MemberLedger.class,PointsReservationServiceImpl.class,PointsServiceImpl.class,
            GrowthServiceImpl.class,LevelServiceImpl.class,RefundCompensationServiceImpl.class})
    static class Config {
        @Bean DriverManagerDataSource dataSource() {
            return new DriverManagerDataSource("jdbc:mysql://127.0.0.1:"+System.getenv("MEMBER_DOCKER_PORT")
                    +"/ecommerce_member?useSSL=false","root","");
        }
        @Bean JdbcTemplate db(){ return new JdbcTemplate(dataSource()); }
        @Bean JdbcTransactionManager tx(){ return new JdbcTransactionManager(dataSource()); }
        @Bean ObjectMapper json(){ return new ObjectMapper(); }
        @Bean OrderClient orders(){ return order -> {throw new AssertionError();}; }
        @Bean MybatisSqlSessionFactoryBean session(){
            var factory=new MybatisSqlSessionFactoryBean();
            factory.setDataSource(dataSource());
            return factory;
        }
    }

    Prepare prepare(String order,int n) {
        Points p=new Points("ORDER_DEDUCTION",n);
        return new Prepare(identify(order,order,701,p,null),p,null);
    }

    @Test void lifecycle() throws Exception {
        try(var context=new AnnotationConfigApplicationContext(Config.class)) {
            var ledger=context.getBean(MemberLedger.class);
            var db=context.getBean(JdbcTemplate.class);
            db.update("INSERT INTO member_level(id,name,level_code,sort_order,growth_threshold) VALUES(1,'base','REGULAR',1,0)");
            db.update("INSERT INTO member_profile(id,user_id,level_id,available_points) VALUES(1,701,1,3000)");
            db.update("""
                INSERT INTO points_transaction(id,user_id,direction,amount,balance_after,source_type,source_id,biz_key,expire_at)
                VALUES(1,701,'EARN',80,80,'TEST','1','1',NOW()+INTERVAL 1 DAY),
                (2,701,'EARN',2920,3000,'TEST','2','2',NOW()+INTERVAL 2 DAY)
                """);
            var empty=prepare("empty",200);
            var a=new Abort(empty.identity(),1);
            assertTrue(ledger.abort(a).seals(a));
            assertEquals(State.ABORTED,ledger.prepare(empty).state());
            var x=prepare("X",200);
            assertTrue(ledger.prepare(x).confirms(x));
            assertTrue(ledger.prepare(x).confirms(x));
            assertThrows(MemberLedger.Conflict.class,()->ledger.prepare(prepare("X",199)));
            assertEquals(2800,db.queryForObject("SELECT available_points FROM member_profile",Integer.class));
            assertEquals(2,db.queryForObject("SELECT COUNT(*) FROM points_consume_detail",Integer.class));
            var list=new ArrayList<RefundEvidence>();
            var ids=new HashSet<String>();
            int sum=0;
            var paid=BigDecimal.valueOf(17);
            for(int n:new int[]{0,3,4,10}) {
                sum+=n;
                if(n>0) {
                    ids.add("R"+n);
                    list.add(new RefundEvidence("pay","R"+n,"X",701,paid,BigDecimal.valueOf(n),BigDecimal.valueOf(sum),
                        sum==17?RefundType.FULL:RefundType.PARTIAL,"SUCCESS",Instant.now(),
                        List.of(new Association("K"+n,null,null,null,"manual")),"{}"));
                }
                var t=new Outcome("X","X",701,sum+1,Target.PAID,true,false,false,null,200,paid,
                        "manual",BigDecimal.valueOf(sum),sum==17,ids);
                if(n>0) assertThrows(MemberLedger.Conflict.class,()->ledger.apply(t,List.of()));
                assertEquals(ledger.apply(t,list),ledger.apply(t,list));
                assertEquals(sum*200/17,db.queryForObject("SELECT restored FROM member_order_finance WHERE order_no='X'",Integer.class));
                assertEquals(17-sum,db.queryForObject("SELECT growth_value FROM member_profile",Integer.class));
            }
            assertEquals(3000,db.queryForObject("SELECT available_points FROM member_profile",Integer.class));
            var z=prepare("Z",1900);
            ledger.prepare(z);
            var zero=BigDecimal.ZERO;
            var t=new Outcome("Z","Z",701,1,Target.MANUAL_FULL_BEFORE_ACCEPT,false,false,false,null,1900,
                    zero,"manual",zero,true,Set.of("zero"));
            ledger.apply(t,List.of(new RefundEvidence("p","zero","Z",701,zero,zero,zero,RefundType.FULL,"SUCCESS",
                    Instant.now(),List.of(new Association("k",null,null,null,"manual")),"{}")));
            assertEquals(3000,db.queryForObject("SELECT available_points FROM member_profile",Integer.class));

            var unpaid=new Outcome("N","N",701,3,Target.CANCELLED_UNPAID,false,true,false,null,0,
                    paid,null,zero,false,Set.of());
            assertTrue(ledger.apply(unpaid,List.of()).confirms(unpaid,Asset.POINTS));
            var stale=new Outcome("N","N",701,2,Target.PAID,true,false,false,null,0,paid,null,zero,false,Set.of());
            assertThrows(MemberLedger.Conflict.class,()->ledger.apply(stale,List.of()));
            assertEquals(0,db.queryForObject("SELECT growth_value FROM member_profile",Integer.class));

            var reject=prepare("insufficient",3001);
            assertEquals(State.REJECTED,ledger.prepare(reject).state());
            assertEquals(State.ABORTED,ledger.abort(new Abort(reject.identity(),1)).state());
            var hold=prepare("Y",100);
            ledger.prepare(hold);
            db.update("UPDATE checkout_release_gate SET enabled=0");
            var abort=new Abort(hold.identity(),1);
            assertThrows(MemberLedger.Conflict.class,()->ledger.abort(abort));
            assertEquals(State.HELD,ledger.get(hold.identity().branchKey()).state());
            db.update("UPDATE checkout_release_gate SET enabled=1");
            db.update("""
                UPDATE points_consume_detail SET expire_at=NOW()-INTERVAL 1 DAY
                WHERE reservation_id=(SELECT id FROM points_reservation WHERE order_no='Y')
                """);
            assertTrue(ledger.abort(abort).seals(abort));
            assertTrue(ledger.abort(abort).seals(abort));
            assertEquals(2900,db.queryForObject("SELECT available_points FROM member_profile",Integer.class));
            var cmd=new LegacyCommand("L",701,"g",Asset.POINTS,"701","a".repeat(64));
            var req=new com.ecommerce.member.dto.request.internal.PointsReserveRequest(701L,"L","ORDER_DEDUCTION",100,"reserve:L");
            ledger.legacy(cmd,req);
            ledger.legacy(cmd,null);
            assertThrows(MemberLedger.Conflict.class,()->ledger.legacy(cmd,req));
            assertEquals(2900,db.queryForObject("SELECT available_points FROM member_profile",Integer.class));

            var orders=mock(CheckoutOrders.class);
            var payment=mock(CheckoutPayments.class);
            var json=context.getBean(ObjectMapper.class);
            var http=new MockHttpServletRequest();
            String token=UUID.randomUUID().toString();
            var env=new MockEnvironment().withProperty("checkout.v2.tokens.order-member-get",token)
                    .withProperty("checkout.v2.tokens.member-order-source",token)
                    .withProperty("checkout.v2.tokens.member-order-outcome",token)
                    .withProperty("checkout.v2.tokens.member-payment-refund",token);
            var driver=new CheckoutDriver(env,http,ledger,orders,payment,null,null,null,db,json);
            assertThrows(CheckoutDriver.Denied.class,()->driver.get(x.identity().branchKey()));
            http.addHeader("X-Checkout-Token",token);
            assertEquals(200,driver.get(x.identity().branchKey()).getStatusCode().value());
            http.addHeader("X-Checkout-Token",token);
            assertThrows(CheckoutDriver.Denied.class,()->driver.get(x.identity().branchKey()));

            var missing=prepare("M",200);
            ledger.prepare(missing);
            var source=new Source("M",701,Origin.V2,Phase.ACCEPTED,null,"M",Decision.COMMIT,1L,
                    Map.of(Asset.POINTS,missing.identity().payloadHash()),null,200);
            when(orders.source("M",token)).thenReturn(Result.ok(source));
            var outcome=new Outcome("M","M",701,3,Target.CANCELLED_AFTER_PAY,true,true,false,null,200,
                    paid,"manual",paid,true,Set.of("miss"));
            when(orders.outcome("M",token)).thenReturn(Result.ok(outcome));
            var message=new OrderRefundedMessage("miss","M",701L,paid,"FULL","SUCCESS",
                    java.time.LocalDateTime.now(),"payment-refund:M:miss",null,null,1,paid,"manual1");
            var proof=new RefundEvidence("p","miss","M",701,paid,paid,paid,RefundType.FULL,"SUCCESS",Instant.now(),
                    List.of(new Association("manual1",null,"manual1",1,"manual")),json.writeValueAsString(message));
            var page=Result.ok(new RefundPage(List.of(proof),null));
            when(payment.refunds(null,null,100,token)).thenReturn(page);
            when(payment.refunds("M",null,100,token)).thenAnswer(call -> {
                assertFalse(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive());
                return page;
            });
            driver.reconcile();
            assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM checkout_refund WHERE refund_no='miss' AND applied",Integer.class));
            assertEquals(2900,db.queryForObject("SELECT available_points FROM member_profile",Integer.class));
            assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM checkout_wakeup",Integer.class));
            assertEquals(State.RESTORED,ledger.get(missing.identity().branchKey()).state());

            db.execute("""
                CREATE TRIGGER fail_allocation BEFORE INSERT ON points_consume_detail FOR EACH ROW
                SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='injected after balance debit'
                """);
            var rollback=prepare("rollback",100);
            assertThrows(org.springframework.dao.DataAccessException.class,()->ledger.prepare(rollback));
            db.execute("DROP TRIGGER fail_allocation");
            assertNull(ledger.get(rollback.identity().branchKey()));
            assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM points_reservation WHERE order_no='rollback'",Integer.class));
            assertEquals(2900,db.queryForObject("SELECT available_points FROM member_profile",Integer.class));

            var race=prepare("race",100);
            var barrier=new java.util.concurrent.CyclicBarrier(2);
            try(var pool=java.util.concurrent.Executors.newFixedThreadPool(2)) {
                var first=pool.submit(()->{ barrier.await(); return ledger.prepare(race); });
                var second=pool.submit(()->{ barrier.await(); return ledger.prepare(race); });
                assertEquals(first.get(),second.get());
            }
            assertEquals(2800,db.queryForObject("SELECT available_points FROM member_profile",Integer.class));
            assertEquals(State.ABORTED,ledger.abort(new Abort(race.identity(),1)).state());
            assertEquals(2900,db.queryForObject("SELECT available_points FROM member_profile",Integer.class));

            db.update("DELETE FROM checkout_refund WHERE refund_no='miss'");
            driver.reconcile();
            var old=mock(OrderClient.class);
            var legacyDriver=new CheckoutDriver(env,http,ledger,orders,payment,old,context.getBean(MemberOrderPaymentService.class),null,db,json);
            var order=new com.ecommerce.common.dto.OrderMemberVO();
            order.setUserId(701L);
            order.setOrderNo("early");
            order.setTotalAmount(paid);
            order.setStatus(0);
            when(old.getOrderForMember("early")).thenReturn(Result.ok(order));
            when(orders.source("early",token)).thenReturn(Result.ok(new Source("early",701,Origin.LEGACY,
                    Phase.CREATED,"g",null,null,null,Map.of(),null,0)));
            legacyDriver.route("early",new com.ecommerce.common.dto.OrderPaidMessage("early",1,java.time.LocalDateTime.now()));
            var compHold=prepare("O",200);
            ledger.prepare(compHold);
            ledger.apply(new Outcome("O","O",701,1,Target.PAID,true,false,false,null,200,paid,
                null,BigDecimal.ZERO,false,Set.of()),List.of());
            var comp=new OrderRefundedMessage("refund","O",701L,paid,"FULL","SUCCESS",
                    java.time.LocalDateTime.now(),"compensation-refund:O");
            comp.setCumulativeRefundAmount(paid);
            var evidence=new RefundEvidence("pay","refund","O",701,paid,paid,paid,RefundType.FULL,"SUCCESS",Instant.now(),
                    List.of(new Association("O",null,null,null,"COMPENSATION")),json.writeValueAsString(comp));
            when(orders.source("O",token)).thenReturn(Result.ok(new Source("O",701,Origin.V2,Phase.ACCEPTED,null,"O",
                    Decision.COMMIT,1L,Map.of(Asset.POINTS,compHold.identity().payloadHash()),null,200)));
            when(orders.outcome("O",token)).thenReturn(Result.ok(new Outcome("O","O",701,2,Target.CANCELLED_AFTER_PAY,
                    true,true,false,null,200,paid,"COMPENSATION",paid,true,Set.of("refund"))));
            when(payment.refunds("O",null,100,token)).thenReturn(Result.ok(new RefundPage(List.of(evidence),null)));
            driver.route("O",comp);
            assertAll(
                ()->assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM checkout_refund WHERE refund_no='refund'",Integer.class),"P0-1"),
                ()->assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM checkout_wakeup WHERE order_no='early'",Integer.class),"P0-2"),
                ()->assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM checkout_refund WHERE refund_no='miss'",Integer.class),"P1-3"),
                ()->assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='checkout_guard'",Integer.class),"P1-4"));

            assertThrows(MemberLedger.Conflict.class,()->ledger.apply(outcome,List.of()));
            assertEquals(2900,db.queryForObject("SELECT available_points FROM member_profile",Integer.class));
            driver.route("O",comp);
            assertEquals(200,db.queryForObject("SELECT restored FROM member_order_finance WHERE order_no='O'",Integer.class));
            assertEquals(17,db.queryForObject("SELECT reward_reversed FROM member_order_finance WHERE order_no='O'",Integer.class));
            assertEquals(0,db.queryForObject("SELECT growth_value FROM member_profile",Integer.class));
            comp.setIdempotencyKey("O");
            assertFalse(CheckoutDriver.association(orders.outcome("O",token).getData(),comp,evidence.associations().getFirst()));

            order.setStatus(1);
            legacyDriver.scanOrders();
            assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM checkout_wakeup WHERE order_no='early'",Integer.class));
            assertEquals(17,db.queryForObject("SELECT growth_value FROM member_profile",Integer.class));
            legacyDriver.route("early",new com.ecommerce.common.dto.OrderPaidMessage("early",1,java.time.LocalDateTime.now()));
            assertEquals(17,db.queryForObject("SELECT growth_value FROM member_profile",Integer.class));

            for(String no:List.of("nullExpiry","late")) {
                var captured=new com.ecommerce.common.dto.OrderMemberVO();
                captured.setUserId(701L);
                captured.setOrderNo(no);
                captured.setStatus(no.equals("late")?4:1);
                captured.setTotalAmount(paid);
                captured.setPointsUsed(100);
                when(old.getOrderForMember(no)).thenReturn(Result.ok(captured));
                when(orders.source(no,token)).thenReturn(Result.ok(new Source(no,701,Origin.LEGACY,
                        Phase.CREATED,"g",null,null,null,Map.of(),null,100)));
                ledger.legacy(new LegacyCommand(no,701,"g",Asset.POINTS,"701","b".repeat(64)),
                    new com.ecommerce.member.dto.request.internal.PointsReserveRequest(701L,no,"ORDER_DEDUCTION",100,"reserve:"+no));
                db.update("UPDATE points_reservation SET expired_at=NULL WHERE order_no=?",no);
            }
            legacyDriver.scanOrders();
            assertEquals("CONSUMED",db.queryForObject("SELECT status FROM points_reservation WHERE order_no='nullExpiry'",String.class));
            assertEquals("RELEASED",db.queryForObject("SELECT status FROM points_reservation WHERE order_no='late'",String.class));
            assertEquals(34,db.queryForObject("SELECT growth_value FROM member_profile",Integer.class));

            for(String op:List.of("prepare","abort","outcome","legacy","seal"))
                env.setProperty("checkout.v2.tokens.order-member-"+op,token);
            env.setProperty("checkout.v2.enabled","true");
            new CheckoutGuard(db,env);
            env.setProperty("checkout.v2.enabled","false");
            new CheckoutGuard(db,env);
            assertTrue(CheckoutGuard.configured(env));
            assertThrows(IllegalStateException.class,()->new CheckoutGuard(db,new MockEnvironment()));
            db.update("DELETE FROM checkout_release_gate");
            assertThrows(IllegalStateException.class,()->new CheckoutGuard(db,env));
            db.update("INSERT INTO checkout_release_gate VALUES(1,1)");

            db.update("""
                INSERT INTO checkout_wakeup(order_no,event_type,payload,created_at)
                WITH RECURSIVE seq(n) AS (SELECT 1 UNION ALL SELECT n+1 FROM seq WHERE n<201)
                SELECT CONCAT('batch',n),'OrderPaidMessage','{}',NOW()-INTERVAL 60 SECOND FROM seq
                """);
            when(orders.source(startsWith("batch"),eq(token))).thenAnswer(call -> {
                String no=call.getArgument(0);
                return Result.ok(new Source(no,701,Origin.V2,Phase.ACCEPTED,null,no,Decision.ABORT,1L,Map.of(),null,0));
            });
            long start=System.nanoTime();
            for(int i=0;i<3;i++) legacyDriver.scanOrders();
            System.out.println("201 inbox elapsedMs="+(System.nanoTime()-start)/1_000_000);
            assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM checkout_wakeup WHERE order_no LIKE 'batch%'",Integer.class));
        }
    }
}
