package io.lingua.workspace.learningplan;

import io.lingua.workspace.common.ApiException;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static io.lingua.workspace.learningplan.PlanService.Status.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DirtiesContext
@SpringBootTest
@Testcontainers(disabledWithoutDocker = true)
class PlanIntegrationTest {
    @Container static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4");
    private static final LocalDate DECEMBER = LocalDate.of(2026, 12, 1);
    private static final LocalDate JANUARY = DECEMBER.plusMonths(1);

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", MYSQL::getJdbcUrl);
        registry.add("spring.datasource.username", MYSQL::getUsername);
        registry.add("spring.datasource.password", MYSQL::getPassword);
    }

    @Autowired PlanService plans;
    @Autowired JdbcClient jdbc;

    @Test
    void returnsCalendarAncestorsAndCancelsOnlyPendingDescendants() {
        user(781);
        user(782);
        var parent = create(781, "学习目标", JANUARY, null);
        var first = create(781, "每天精听", DECEMBER.plusDays(5), parent.id());
        var completed = create(781, "复习生词", DECEMBER.plusDays(7), first.id());
        var grandchild = create(781, "复述", DECEMBER.plusDays(8), completed.id());
        var independent = create(781, "新计划", JANUARY, null);
        legacyCompleted(completed.id());

        var selected = plans.calendar(781, DECEMBER, DECEMBER.plusDays(6));
        assertThat(selected).extracting(PlanService.Plan::id).containsExactly(first.id(), parent.id());
        assertThat(plans.calendar(782, DECEMBER, JANUARY)).isEmpty();
        assertThatThrownBy(() -> create(782, "其他账号", DECEMBER, parent.id()))
                .isInstanceOfSatisfying(ApiException.class, error -> assertThat(error.code()).isEqualTo("NOT_FOUND"));
        assertThatThrownBy(() -> plans.update(782, Long.parseLong(first.id()), status(CANCELLED)))
                .isInstanceOfSatisfying(ApiException.class, error -> assertThat(error.code()).isEqualTo("NOT_FOUND"));

        plans.update(781, Long.parseLong(parent.id()), status(CANCELLED));
        assertThat(plans.calendar(781, DECEMBER, JANUARY))
                .extracting(PlanService.Plan::status).containsExactly(CANCELLED, COMPLETED, CANCELLED, CANCELLED, PLANNED);
        assertThat(plans.calendar(781, DECEMBER.plusDays(8), DECEMBER.plusDays(8)))
                .extracting(PlanService.Plan::id).containsExactly(first.id(), completed.id(), grandchild.id(), parent.id());
        assertThat(plans.calendar(781, JANUARY, JANUARY)).extracting(PlanService.Plan::id).containsExactly(parent.id(), independent.id());
        assertThatThrownBy(() -> plans.update(781, Long.parseLong(completed.id()), status(PLANNED)))
                .isInstanceOfSatisfying(ApiException.class, error -> assertThat(error.code()).isEqualTo("INVALID_LEARNING_PLAN"));
        assertThatThrownBy(() -> create(781, "已取消计划下的新增事项", DECEMBER, completed.id()))
                .isInstanceOfSatisfying(ApiException.class, error -> assertThat(error.code()).isEqualTo("LEARNING_PLAN_PARENT_CANCELLED"));
    }

    @Test
    void detailsIncludeOnlyDirectChildrenAcrossDatesAndIndicateCancelledAncestors() {
        user(786);
        user(787);
        var root = create(786, "长期目标", DECEMBER, null);
        var first = create(786, "第一阶段", DECEMBER, root.id());
        var later = create(786, "第二阶段", JANUARY.plusMonths(5), root.id());
        var grandchild = create(786, "阶段练习", JANUARY.plusMonths(7), later.id());
        var rootId = Long.parseLong(root.id());
        var laterId = Long.parseLong(later.id());
        var grandchildId = Long.parseLong(grandchild.id());

        var detail = plans.detail(786, rootId);
        assertThat(detail.plan()).isEqualTo(root);
        assertThat(detail.parent()).isNull();
        assertThat(detail.cancelledAncestor()).isFalse();
        assertThat(detail.canAddChild()).isTrue();
        assertThat(detail.children()).containsExactly(first, later);
        assertThat(plans.detail(786, laterId).parent()).isEqualTo(root);
        assertThat(plans.detail(786, laterId).children()).containsExactly(grandchild);
        assertThatThrownBy(() -> plans.detail(787, rootId))
                .isInstanceOfSatisfying(ApiException.class, error -> assertThat(error.code()).isEqualTo("NOT_FOUND"));

        legacyCompleted(later.id());
        legacyCompleted(grandchild.id());
        plans.update(786, rootId, status(CANCELLED));
        var completedGrandchild = plans.detail(786, grandchildId);
        assertThat(completedGrandchild.plan().status()).isEqualTo(COMPLETED);
        assertThat(completedGrandchild.parent().status()).isEqualTo(COMPLETED);
        assertThat(completedGrandchild.cancelledAncestor()).isTrue();
        assertThat(completedGrandchild.canAddChild()).isFalse();
        var cancelledRoot = plans.detail(786, rootId);
        assertThat(cancelledRoot.cancelledAncestor()).isFalse();
        assertThat(cancelledRoot.canAddChild()).isFalse();

        var deepest = create(786, "另一项目", JANUARY, null);
        for (int depth = 1; depth < 8; depth++) {
            assertThat(plans.detail(786, Long.parseLong(deepest.id())).canAddChild()).isTrue();
            deepest = create(786, "第 " + (depth + 1) + " 层", JANUARY, deepest.id());
        }
        assertThat(plans.detail(786, Long.parseLong(deepest.id())).canAddChild()).isFalse();
    }

    @Test
    void keepsOrderedVideoSnapshotsAfterPurgeAndRejectsForeignVideos() {
        user(783);
        user(784);
        video(783, 791, "第一课", 34000L);
        video(783, 792, "第二课", null);
        jdbc.sql("UPDATE video SET media_kind='AUDIO',original_filename='example.mp3' WHERE id=792").update();
        video(784, 793, "其他账号的视频", null);

        var item = plans.create(783, new PlanController.Create("精听", "跟读两次", null, DECEMBER, null, List.of("792", "791", "792")));
        long id = Long.parseLong(item.id());
        assertThat(item.startDate()).isEqualTo(DECEMBER);
        assertThat(item.videos()).containsExactly(new PlanService.Video("792", "第二课", null, true, "AUDIO", 0, false, false),
                new PlanService.Video("791", "第一课", 34000L, true, "VIDEO", 0, false, false));
        assertThatThrownBy(() -> plans.update(783, id, new PlanController.Update(null, null, null, null, List.of("793"), null)))
                .isInstanceOfSatisfying(ApiException.class, error -> assertThat(error.code()).isEqualTo("NOT_FOUND"));

        var edge=new PlanService.Edge("791","792");
        var linked=plans.update(783,id,new PlanController.Update(null,null,null,null,null,null,List.of(edge)));
        assertThat(linked.dependencies()).containsExactly(edge);
        assertThatThrownBy(()->plans.update(783,id,new PlanController.Update(null,null,null,null,null,null,
                List.of(edge,new PlanService.Edge("792","791"))))).isInstanceOf(ApiException.class);
        jdbc.sql("DELETE FROM video WHERE id=791").update();
        jdbc.sql("UPDATE video SET title='第二课新标题',duration_ms=12000 WHERE id=792").update();
        var changed = plans.update(783, id, new PlanController.Update("复习", "", JANUARY, JANUARY, List.of("791", "792"), null));
        assertThat(changed.dueDate()).isEqualTo(JANUARY);
        assertThat(changed.title()).isEqualTo("复习");
        assertThat(changed.notes()).isEmpty();
        assertThat(changed.dependencies()).containsExactly(edge);
        assertThat(changed.videos()).containsExactly(new PlanService.Video("791", "第一课", 34000L, false, null, 0, false, false),
                new PlanService.Video("792", "第二课新标题", 12000L, true, "AUDIO", 0, false, false));
        assertThat(plans.calendar(783, DECEMBER, DECEMBER.plusDays(7))).isEmpty();
        assertThat(plans.update(783, id, new PlanController.Update(null, null, null, null, List.of(), null)).videos()).isEmpty();
    }

    @Test
    void includesBothEndsAndDaysInsideAnIntervalAndValidatesIndependentChanges() {
        user(785);
        var start = DECEMBER.plusDays(27);
        var due = JANUARY.plusDays(5);
        var plan = plans.create(785, new PlanController.Create("假期精听", "", start, due, null, List.of()));
        long id = Long.parseLong(plan.id());

        assertThat(plans.calendar(785, start.minusDays(1), start.minusDays(1))).isEmpty();
        assertThat(plans.calendar(785, start, start)).containsExactly(plan);
        assertThat(plans.calendar(785, JANUARY, JANUARY)).containsExactly(plan);
        assertThat(plans.calendar(785, due, due)).containsExactly(plan);
        assertThat(plans.calendar(785, due.plusDays(1), due.plusDays(1))).isEmpty();
        assertThatThrownBy(() -> plans.create(785, new PlanController.Create("反向区间", "", due, start, null, List.of())))
                .isInstanceOfSatisfying(ApiException.class, error -> assertThat(error.code()).isEqualTo("INVALID_LEARNING_PLAN"));
        assertThatThrownBy(() -> plans.update(785, id, new PlanController.Update(null, null, null, start.minusDays(1), null, null)))
                .isInstanceOfSatisfying(ApiException.class, error -> assertThat(error.code()).isEqualTo("INVALID_LEARNING_PLAN"));
        assertThat(plans.calendar(785, start, start)).containsExactly(plan);

        var laterStart = plans.update(785, id, new PlanController.Update(null, null, JANUARY, null, null, null));
        assertThat(laterStart.startDate()).isEqualTo(JANUARY);
        assertThat(laterStart.dueDate()).isEqualTo(due);
        assertThat(plans.calendar(785, start, start)).isEmpty();
        var laterEnd = plans.update(785, id, new PlanController.Update(null, null, null, due.plusDays(1), null, null));
        assertThat(laterEnd.startDate()).isEqualTo(JANUARY);
        assertThat(laterEnd.dueDate()).isEqualTo(due.plusDays(1));
    }

    @Test
    void deletesTheOwnedSubtreeWithoutDeletingItsMediaOrSiblingPlans() {
        user(788);
        user(789);
        video(788, 794, "精听素材", 34000L);
        var root = plans.create(788, new PlanController.Create("学习目标", "", null, DECEMBER, null, List.of("794")));
        var child = plans.create(788, new PlanController.Create("精听", "", null, JANUARY, root.id(), List.of("794")));
        var grandchild = create(788, "阶段复习", JANUARY.plusMonths(1), child.id());
        var sibling = create(788, "口语练习", JANUARY, root.id());
        long childId = Long.parseLong(child.id());
        long grandchildId = Long.parseLong(grandchild.id());
        legacyCompleted(grandchild.id());

        assertThatThrownBy(() -> plans.delete(789, childId))
                .isInstanceOfSatisfying(ApiException.class, error -> assertThat(error.code()).isEqualTo("NOT_FOUND"));
        assertThat(plans.detail(788, childId).children()).containsExactly(plans.detail(788, grandchildId).plan());

        plans.delete(788, childId);

        assertThat(plans.calendar(788, DECEMBER, JANUARY.plusMonths(1))).containsExactly(root, sibling);
        assertThat(plans.detail(788, Long.parseLong(root.id())).children()).containsExactly(sibling);
        assertThatThrownBy(() -> plans.detail(788, grandchildId))
                .isInstanceOfSatisfying(ApiException.class, error -> assertThat(error.code()).isEqualTo("NOT_FOUND"));
        assertThat(jdbc.sql("SELECT COUNT(*) FROM learning_plan_video WHERE plan_id=:id")
                .param("id", childId).query(Long.class).single()).isZero();
        assertThat(jdbc.sql("SELECT COUNT(*) FROM video WHERE id=794").query(Long.class).single()).isOne();
    }

    @Test
    void limitsChildResourcesAndProtectsTheParentSelection() {
        user(780);
        video(780, 795, "父计划视频", 34000L);
        video(780, 796, "其他视频", 34000L);
        var root = plans.create(780, new PlanController.Create("目标", "", null, DECEMBER, null, List.of("795")));
        long rootId = Long.parseLong(root.id());
        assertThatThrownBy(() -> plans.create(780, new PlanController.Create("子计划", "", null, DECEMBER, root.id(), List.of("796"))))
                .isInstanceOfSatisfying(ApiException.class, error -> assertThat(error.code()).isEqualTo("INVALID_LEARNING_PLAN"));
        var child = plans.create(780, new PlanController.Create("子计划", "", null, DECEMBER, root.id(), List.of("795")));
        long childId = Long.parseLong(child.id());
        var outside = new PlanController.Update(null, null, null, null, List.of("796"), null);
        assertThatThrownBy(() -> plans.update(780, childId, outside))
                .isInstanceOfSatisfying(ApiException.class, error -> assertThat(error.code()).isEqualTo("INVALID_LEARNING_PLAN"));
        assertThatThrownBy(() -> plans.update(780, rootId, outside))
                .isInstanceOfSatisfying(ApiException.class, error -> assertThat(error.code()).isEqualTo("LEARNING_PLAN_VIDEO_IN_CHILD"));

        // Reproduce a reference saved by a legacy version, outside its ancestor's selection.
        jdbc.sql("INSERT INTO learning_plan_video(plan_id,video_id,display_order,saved_title) VALUES (:plan,796,1,'其他视频')")
                .param("plan", childId).update();
        assertThat(plans.detail(780, rootId).children()).containsExactly(child);
        assertThat(plans.detail(780, childId).plan()).isEqualTo(child);
        assertThat(plans.calendar(780, DECEMBER, DECEMBER)).containsExactly(root, child);
        plans.update(780, childId, new PlanController.Update(null, null, null, null, List.of(), null));
        assertThat(plans.update(780, rootId, outside).videos()).extracting(PlanService.Video::id).containsExactly("796");
    }

    @Test
    void tracksEachVideoOncePerRootAndKeepsOverridesSeparateFromPlayback() {
        user(790);
        user(799);
        video(790, 801, "上", 60000L);
        video(790, 802, "下", 60000L);
        var root = plans.create(790, new PlanController.Create("课程", "", null, DECEMBER, null, List.of("801","802")));
        var child = plans.create(790, new PlanController.Create("单元", "", null, JANUARY, root.id(), List.of("801")));
        var nested = plans.create(790, new PlanController.Create("练习", "", null, JANUARY, child.id(), List.of("801")));
        var other = plans.create(790, new PlanController.Create("另一个计划", "", null, DECEMBER, null, List.of("801")));
        long id = Long.parseLong(root.id()), subId = Long.parseLong(child.id());
        assertThatThrownBy(() -> plans.update(790, id, status(COMPLETED)))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("INVALID_LEARNING_PLAN"));
        assertThatThrownBy(() -> plans.setVideoCompletion(799, id, 801, true))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("NOT_FOUND"));
        assertThatThrownBy(() -> plans.setVideoCompletion(790, subId, 802, true))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("NOT_FOUND"));
        jdbc.sql("""
                INSERT INTO study_progress(user_id,video_id,position_ms,completed) VALUES
                    (790,801,30000,false),(790,802,60000,false)
                """).update();
        var partial = plans.detail(790, id);
        assertThat(partial.plan().progressPercent()).isEqualTo(75);
        assertThat(partial.children().getFirst().progressPercent()).isEqualTo(50);
        assertThat(partial.branches().get(child.id()).getFirst().id()).isEqualTo(nested.id());
        assertThat(partial.plan().videos().getLast().completed()).isTrue();
        plans.setVideoCompletion(790, subId, 801, true);
        assertThat(plans.detail(790, id).plan().status()).isEqualTo(COMPLETED);
        assertThat(plans.detail(790, Long.parseLong(other.id())).plan().status()).isEqualTo(PLANNED);
        var reverted = plans.setVideoCompletion(790, id, 801, false);
        assertThat(reverted.children().getFirst().progressPercent()).isEqualTo(50);
        jdbc.sql("UPDATE study_progress SET completed=true,position_ms=9000 WHERE user_id=790 AND video_id=801").update();
        assertThat(plans.calendar(790, DECEMBER, DECEMBER).getFirst().status()).isEqualTo(COMPLETED);
        plans.setVideoCompletion(790, Long.parseLong(nested.id()), 801, false);
        plans.update(790, id, new PlanController.Update("新标题", null, null, null, List.of("802","801"), null));
        var unchecked = plans.detail(790, id);
        assertThat(unchecked.plan().status()).isEqualTo(PLANNED);
        assertThat(unchecked.plan().progressPercent()).isEqualTo(50);
        assertThat(unchecked.children().getFirst().videos().getFirst().completed()).isFalse();
        assertThat(unchecked.plan().videos().getLast().positionMs()).isEqualTo(9000);
        assertThat(plans.detail(790, Long.parseLong(other.id())).plan().status()).isEqualTo(COMPLETED);
        assertThat(plans.setVideoCompletion(790, id, 801, true).plan().progressPercent()).isEqualTo(100);
    }

    private void legacyCompleted(String planId) {
        jdbc.sql("UPDATE learning_plan SET status='COMPLETED' WHERE id=:id").param("id", Long.parseLong(planId)).update();
    }

    private PlanService.Plan create(long user, String title, LocalDate due, String parent) {
        return plans.create(user, new PlanController.Create(title, "", null, due, parent, List.of()));
    }

    private PlanController.Update status(PlanService.Status status) {
        return new PlanController.Update(null, null, null, null, null, status);
    }

    private void user(long id) {
        jdbc.sql("""
                INSERT INTO sys_user(id,username,email,password_hash,nickname)
                VALUES (:id,:name,:email,'test-fixture-hash',:name)
                """).param("id", id).param("name", "learn" + id).param("email", "learn" + id + "@example.invalid").update();
        jdbc.sql("INSERT INTO library_folder(id,user_id,name,root_flag) VALUES (:id,:id,'资料库',TRUE)").param("id", id).update();
    }

    private void video(long user, long id, String title, Long duration) {
        jdbc.sql("""
                INSERT INTO video(id,user_id,folder_id,title,original_filename,size_bytes,duration_ms,media_status)
                VALUES (:id,:user,:user,:title,'example.mp4',1000,:duration,'READY')
                """).param("id", id).param("user", user).param("title", title).param("duration", duration).update();
    }
}
