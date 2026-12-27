package io.lingua.workspace.ai;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class DailyCoachTest {
    private final ObjectMapper json=new ObjectMapper();
    private final LocalDate date=LocalDate.of(2026,12,31);
    private final DailyCoach.Signals signals=new DailyCoach.Signals(9,6,1,2,45,6,2);

    @Test
    void onlySendAggregatesAndRepairActionsOutsideTheCurrentLibrary() {
        var prompts=new ArrayList<String>();
        var provider=new ProviderService(null,json,null,null,null,null) {
            @Override ModelSnapshot snapshot(long user,long id,String purpose) {
                assertThat(user).isEqualTo(671329);
                assertThat(id).isEqualTo(89);
                assertThat(purpose).isEqualTo("ASSISTANT");
                return new ModelSnapshot("89","fixture","5","OPENAI_COMPATIBLE","",1,1,"private label");
            }
            @Override Connection checkedConnection(long user,ModelSnapshot model,String purpose) {
                return new Connection("","",15000,0);
            }
        };
        var client=new OpenAiClient(json,null) {
            @Override String structured(ProviderService.Connection connection,String model,String prompt,
                    List<ChatImage> images,UsageContext usage,Runnable checkCancelled,boolean jsonMode) {
                assertThat(images).isEmpty();
                checkCancelled.run();
                prompts.add(prompt);
                if (prompts.size()==1) return """
                        {"reason":"out of scope","steps":[{"action":"PRACTICE","weight":1,"instruction":"no"}]}
                        """;
                return """
                        {"reason":"六张卡片已到期","steps":[
                          {"action":"REVIEW","weight":3,"instruction":"先回忆再核对"},
                          {"action":"LISTEN","weight":1,"instruction":"跟读一句"}]}
                        """;
            }
        };
        var coach=new DailyCoach(null,null,provider,client,json);
        var input=new DailyCoach.Request("Asia/Shanghai",DailyCoach.Focus.SPEAKING,12,"89",false,List.of("CET4"));
        var actual=coach.plan(671329,input,date,signals,new DailyCoach.Material("94320871",true),false);
        assertThat(prompts).hasSize(2).allSatisfy(p->{
            assertThat(p).contains("CET4","SPEAKING","LISTEN","REVIEW","45").doesNotContain(
                    "94320871","671329","Asia/Shanghai","private label","PRACTICE");
        });
        assertThat(actual.ai()).isTrue();
        assertThat(actual.videoId()).isEqualTo("94320871");
        assertThat(actual.steps()).extracting(DailyCoach.Step::minutes).containsExactly(9,3);
    }

    @Test
    void validatesEachSuggestionAndRequiresDueReview() throws Exception {
        var allowed=Map.of("REVIEW","review","LISTEN","listen");
        String review="{\"action\":\"REVIEW\",\"weight\":2,\"instruction\":\"test\"}";
        String listen=review.replace("REVIEW","LISTEN");
        for(String steps:List.of("",listen,review+","+review,review.replace("2","0"),
                review.replace("2","3.4"),review.replace("2","999999999999"),
                review.replace("test","https://example.test"),review+",{}",review.replace("test"," "))) {
            var node=json.readTree("{\"reason\":\"ok\",\"steps\":["+steps+"]}");
            assertThat(DailyCoach.valid(node,allowed)).as(steps).isFalse();
        }
    }

    @Test
    void localPlanNeverNeedsAIAndAlwaysFitsIncludingFiveMinuteSessions() {
        var coach=new DailyCoach(null,null,null,null,json);
        for(int minutes=5;minutes<=60;minutes++) for(var focus:DailyCoach.Focus.values()) {
            var input=new DailyCoach.Request("UTC",focus,minutes,null,true,null);
            var plan=coach.plan(1,input,date,signals,new DailyCoach.Material("15",false),true);
            assertThat(plan.ai()).isFalse();
            assertThat(plan.steps()).hasSizeBetween(1,3);
            assertThat(plan.steps().getFirst().action()).isEqualTo("REVIEW");
            assertThat(plan.steps()).extracting(DailyCoach.Step::action).doesNotHaveDuplicates().doesNotContain("PRACTICE");
            assertThat(plan.steps()).allSatisfy(s->{
                assertThat(s.minutes()).isPositive();
                assertThat(s.instruction()).doesNotContain("麦克风");
            });
            assertThat(plan.steps().stream().mapToInt(DailyCoach.Step::minutes).sum()).isEqualTo(minutes);
        }
    }
}
