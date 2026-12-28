USE ecommerce_member;
INSERT INTO member_level(id,name,level_code,sort_order,growth_threshold) VALUES(1,'base','REGULAR',1,0);
INSERT INTO member_profile(id,user_id,level_id,available_points) VALUES(1,701,1,3000);
INSERT INTO points_transaction(id,user_id,direction,amount,balance_after,source_type,source_id,biz_key,expire_at)
VALUES(1,701,'EARN',80,80,'TEST','1','1',NOW()+INTERVAL 1 DAY),
(2,701,'EARN',2920,3000,'TEST','2','2',NOW()+INTERVAL 2 DAY);
USE ecommerce_coupon;
INSERT INTO coupon_template(id,name,type,discount_amount,status,min_amount) VALUES(1,'sandbox','FLAT',1,1,0);
INSERT INTO user_coupon(id,user_id,template_id) VALUES(901,701,1),(902,701,1),(903,701,1),(904,701,1),(905,701,1),(906,701,1),(907,701,1),(908,701,1),(909,701,1),(910,701,1),(911,701,1),(912,701,1),(913,701,1);
