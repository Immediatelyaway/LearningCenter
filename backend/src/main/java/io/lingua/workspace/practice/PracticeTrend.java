package io.lingua.workspace.practice;

import io.lingua.workspace.common.ApiException;
import io.lingua.workspace.common.Auth;
import java.security.Principal;
import java.sql.Timestamp;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/practice")
class PracticeTrend {
    private final JdbcClient jdbc;
    PracticeTrend(JdbcClient jdbc) { this.jdbc=jdbc; }
    record Bucket(LocalDate day, String material, String outcome) {}
    record Count(LocalDate day, String material, String outcome, int count) {}

    @GetMapping("/trend")
    List<Count> trend(Principal principal,@RequestParam LocalDate end,@RequestParam String timeZone) {
        long user=Auth.userId(principal);
        ZoneId zone;
        try { zone=ZoneId.of(timeZone); }
        catch (DateTimeException e) { throw ApiException.badRequest("INVALID_TIME_ZONE","时区无效"); }
        if (end.getYear()<1000 || end.getYear()>9999) throw ApiException.badRequest("INVALID_DATE","日期无效");
        var start=Timestamp.from(end.minusDays(29).atStartOfDay(zone).toInstant());
        var until=Timestamp.from(end.plusDays(1).atStartOfDay(zone).toInstant());
        var counts=new LinkedHashMap<Bucket,Integer>();
        jdbc.sql("""
                SELECT i.activity_at,i.material,i.outcome FROM practice_item i JOIN practice_round r ON i.round_id=r.id
                WHERE r.user_id=? AND i.hidden=FALSE AND i.activity_at>=? AND i.activity_at<?
                    AND i.outcome IN ('correct','incorrect','known','unknown')
                UNION ALL
                SELECT answered_at,material,outcome FROM video_practice_answer
                WHERE user_id=? AND answered_at>=? AND answered_at<?
                """).params(user,start,until,user,start,until).query((RowCallbackHandler) rs -> {
                    var day=rs.getTimestamp(1).toInstant().atZone(zone).toLocalDate();
                    counts.merge(new Bucket(day,rs.getString(2),rs.getString(3)),1,Integer::sum);
                });
        return counts.entrySet().stream().map(e->new Count(e.getKey().day(),e.getKey().material(),
                e.getKey().outcome(),e.getValue())).toList();
    }
}
