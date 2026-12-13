"""Choose study tags separately from source membership in the bundled English dictionary."""

import re


SCHOOL = ("PRIMARY", "JUNIOR", "SENIOR")
EXAMS = frozenset("ZHONGKAO GAOKAO CET4 CET6 POSTGRAD IELTS TOEFL GRE SAT TEM4 TEM8 TOEIC".split())
ADVANCED_EXAMS = EXAMS - {"ZHONGKAO", "GAOKAO"}
EXAM_PROGRESSION = (("ZHONGKAO", "GAOKAO"), ("CET4", "CET6"), ("TEM4", "TEM8"))
# Closed-class words, their frequent variants, and a few basic greetings used across levels.
FOUNDATION = frozenset("""
    a an the i me my mine myself we us our ours ourselves you your yours yourself yourselves
    he him his himself she her hers herself it its itself they them their theirs themselves
    this these that those all each every some any both either neither other another such no none
    what whatever which whichever who whom whose when where why how there here yes not
    and or but nor so yet if as than because whether although though while unless
    of at to in on by for from with about into onto upon over under up down off out through
    across between among until since before after during without within against around above below
    am is are was were be being been do does did doing done have has had having
    can cannot could may might must shall should will would
    i'm i've i'll i'd you're you've you'll you'd he's he'll he'd she's she'll she'd it's it'll
    we're we've we'll we'd they're they've they'll they'd that's there's isn't aren't wasn't weren't
    don't doesn't didn't haven't hasn't hadn't can't couldn't won't wouldn't shouldn't mustn't
    hello hi bye goodbye thanks
""".split())

# Plain main definitions must have a signal specific to the field. A shorthand marker alone
# says that a sense occurred in a specialist source, even for words such as "right".
DOMAIN_SIGNALS = {code: re.compile(pattern) for code, pattern in {
    "DOMAIN_COMPUTING": r"中央處理|中央处理|[電电][腦脑]|[計计]算[機机]|[編编]程|演算法|算法|數據庫|数据库|资料库|[軟软][件體]|[硬韌韧][件體]|編譯器|编译器|操作系[統统]|字[節节]|位[元组]|[處处]理器|伺服器|服務器|服务器|存[儲储]器|[緩缓]衝存|应用程序接口|程式介面|路由器|網址|网址|網頁|网页|網卡|网卡|鼠[標标]|游標|光標|光标|源[代程][碼码式]",
    "DOMAIN_CHEMISTRY": r"化[學学]|化合物|[鹵卤氟氯溴碘硫]化|酸[酯根鹽盐]|氨基酸|核[苷酸]|氫氧化|氢氧化|[烷烯炔]基|[醛酮酚]基|[羧羟]基|聚合物|[電电]解[質质]|化[學学]元素|同位素|反[應应]式",
    "DOMAIN_MEDICINE": r"[醫医][學学療疗師师院藥药]|臨床|临床|病[症變变灶理患]|症[候狀状]|[腫肿]瘤|癌|[診诊][斷断療疗]|[療疗]法|手[術术]|[處处]方|疫苗|病原|麻醉|抗生素|解剖|血[壓压糖栓]|骨折|呼吸道",
    "DOMAIN_ECONOMICS_FINANCE": r"[經经]濟|经济|[銀银]行|[證证]券|股票|基金|期[貨货]|利率|匯率|汇率|通[貨货]|通[脹胀]|資[產产金本]|资[产金本]|[債债][券務务]|[會会][計计]|[財财][政務务富]|[貨货][幣币]|[貸贷]款|[貿贸]易|[關关][稅税]",
    "DOMAIN_ENGINEERING": r"土木工程|机械工程|機械工程|技[術术]工程|制造工艺|製造工藝|[電电][路壓压流感阻容磁線线極极]|半[導导][體体]|[傳传]感器|[發发][動动][機机]|[變变][壓压]器|[絕绝][緣缘]|[齒齿][輪轮]|[焊銲]接|[軸轴]承|[電电]真空",
    "DOMAIN_LAW": r"法律|法[規规庭官院典]|[審审]判|[訴诉][訟讼]|司法|立法|刑[事法罰罚]|民事|[違违]法|犯罪|[檢检]察|[陪]審|陪审|公[證证]|仲裁|[專专]利局",
    "DOMAIN_BUSINESS": r"[商貿贸]業|商业|[商貿贸]務|商务|[貿贸]易|[營营][銷销]|[採采][購购]|合同|合[約约]|投[標标]|招[標标]|[經经][營营]|公司|企[業业]",
    "DOMAIN_BIOLOGY": r"生物[學学]|微生物|生[態态][學学]|[遺遗][傳传]|[細细]胞|基因|免疫|胚胎|[酶脢]|蛋白[質质]|病毒|有[絲丝]分裂",
    "DOMAIN_PHARMACY": r"[藥药][學学理品劑剂物效方店]|活性成分|[製制][劑剂]|抗生素|[處处]方|[膠胶]囊",
    "DOMAIN_MATHEMATICS": r"[數数][學学]|方程|[積积]分|微分|[幾几]何|代[數数]|向量|矩[陣阵]|[負负]指[數数]|正弦|餘弦|余弦|拓扑|拓撲",
    "DOMAIN_PHYSICS": r"物理[學学]|[動动]力[學学]|力[學学]|熱力|热力|[電电]磁|[聲声][學学]|[光声聲]波|量子|[慣惯]性|粒子|[輻辐]射|超[導导]|[熵]",
    "DOMAIN_GEOGRAPHY_GEOLOGY": r"地[質质][學学]|地[質质]|地貌|地層|地层|岩[層层石]|礦[物石]|矿[物石]|火山岩|地理[學学]|板[塊块]運動|板块运动",
    "DOMAIN_ASTRONOMY": r"天文|[恆恒]星|行星|彗星|[隕陨]石|星系|[銀银]河|光年|日食|月食|黑洞|小行星",
    "DOMAIN_METEOROLOGY": r"[氣气]象|[氣气][壓压]|[颱台]風|台风|[熱热][帶带][氣气]旋|雨量|降水|[風风][速向]|氣候|气候|凝結核|凝结核",
    "DOMAIN_ZOOLOGY": r"[動动]物[學学]|脊椎[動动]物|昆[蟲虫]|哺乳|[鳥鸟]類|鸟类|[鱗鳞]翅|幼[蟲虫]|甲[殼壳]|[觸触]角",
    "DOMAIN_BOTANY": r"植物[學学]|[胚根]芽|葉綠素|叶绿素|花粉|花序|花蕊|花瓣|胞[芽囊]|韌皮|韧皮|維管|维管|萌發|萌发",
    "DOMAIN_LINGUISTICS": r"[語语]言[學学]|[語语]法|[語语]音|音素|音位|音[節节]|詞[綴缀]|词[綴缀]|句法|形[態态][學学]|[詞词]素|名[詞词]|[動动][詞词]|助[詞词]",
    "DOMAIN_MUSIC": r"音[樂乐]|和弦|[調调]式|[譜谱]|音域|[鋼钢]琴|[樂乐]器|[樂乐]章|小提琴|交[響响]|音[階阶]",
    "DOMAIN_SPORTS": r"體育|体育|球[場场員员賽赛]|[籃篮]球|足球|[網网]球|棒球|田[徑径]|[體体]操|[舉举]重|馬拉松|马拉松",
    "DOMAIN_TRANSPORT": r"交[通運运]|航[空海線线運运程道]|船舶|港[灣湾]|[鐵铁]路|[車车]站|[車车]輛|车辆|[列火]車|列车|汽車|汽车|公路|[貨货]運|货运",
    "DOMAIN_PSYCHOLOGY": r"心理[學学]|精神分析|[認认]知行[為为]|恐[懼惧]症|神[經经]症|[潛潜]意[識识]|[強强]迫症",
    "DOMAIN_PUBLISHING": r"[印]刷|排版|印[版張张]|[裝装][訂订]|[書书]籍出版|[鉛铅]字|制版|[膠胶]印",
    "DOMAIN_RELIGION": r"宗教|基督教|佛教|道教|伊斯[蘭兰]|印度教|犹太教|猶太教|[聖圣][經经]|教[義义]|[彌弥]撒|神[學学]",
    "DOMAIN_MILITARY": r"[軍军]事|[軍军]用|武[裝装]|火炮|[艦舰]艇|[戰战][鬥斗]機|战斗机|[導导][彈弹]|[軍军][官銜衔]|[兵]种|[兵]種|[戰战]術|战术",
}.items()}

# Reviewed terms with a defining technical meaning. Only add them when the archive
# contains the term; this list also covers technical meanings that lack a source tag.
DOMAIN_REVIEW = {
    "DOMAIN_COMPUTING": frozenset({"api", "byte", "cache", "cpu", "database", "javascript", "kernel", "port",
        "ram", "rom", "router", "server", "url", "software", "algorithm", "operating system", "computer network",
        "central processing unit", "ip address", "cloud computing", "machine learning", "computer virus"}),
    "DOMAIN_CHEMISTRY": frozenset({"acetone", "acid", "alkali", "acid-base reaction", "molecule", "oxygen", "chemistry", "aspirin"}),
    "DOMAIN_BIOLOGY": frozenset({"virus", "biodiversity", "ecology", "biology", "genetics", "dna", "rna"}),
    "DOMAIN_ENGINEERING": frozenset({"pressure vessel"}),
    "DOMAIN_MATHEMATICS": frozenset({"equation", "variable", "probability distribution"}),
    "DOMAIN_PHYSICS": frozenset({"atom", "atomic nucleus"}),
    "DOMAIN_MEDICINE": frozenset({"angioplasty", "appendicitis", "cardiology", "hypertension", "pneumonia", "medical imaging"}),
    "DOMAIN_PHARMACY": frozenset({"aspirin", "pharmacokinetics", "paracetamol", "acetaminophen"}),
    "DOMAIN_ECONOMICS_FINANCE": frozenset({"finance", "economics", "inflation", "currency exchange", "monetary policy"}),
    "DOMAIN_LAW": frozenset({"habeas corpus", "judicial review", "jurisdiction", "litigation"}),
}
REVIEWED_TERMS = {}
for domain, terms in DOMAIN_REVIEW.items():
    for term in terms:
        REVIEWED_TERMS.setdefault(term, set()).add(domain)

MARKER = re.compile(r"^\s*[\[［【][^\]］】]+[\]］】]")
POLYSEMY = {
    "DOMAIN_COMPUTING": frozenset({"a", "acid", "add", "address", "book", "booklet", "cell", "cloud", "left", "network",
        "object", "right", "set", "variable", "window", "work", "write"}),
    "DOMAIN_CHEMISTRY": frozenset({"ecology", "hypothesis", "virus"}),
    "DOMAIN_ECONOMICS_FINANCE": frozenset({"api", "homework"}),
    "DOMAIN_ENGINEERING": frozenset({"sustain"}),
    "DOMAIN_MEDICINE": frozenset({"mitigate"}),
}


def study_tags(entry, word, codes):
    """Return eligible source tags and any reviewed domain additions for one spelling."""
    if not codes and word not in REVIEWED_TERMS:
        return codes, set()
    ranks = (entry.get("frequency", {}).get(key) for key in ("bnc_rank", "frq_rank"))
    rank = min((value for value in ranks if type(value) is int and value > 0), default=float("inf"))
    elementary = "CEFR_A1" in codes
    grade = next((tag for tag in SCHOOL if tag in codes), None)
    core = bool(codes & {"NGSL", "NGSL_S", "NDL"})
    # A2 alone is too broad: terms like law and environment still have value for exam practice.
    very_common_a2 = "CEFR_A2" in codes and "NDL" in codes and rank <= 400
    foundational = word in FOUNDATION or very_common_a2 or (rank <= 400 and (elementary or grade == "PRIMARY" and core))

    visible = set(codes)
    if foundational:
        visible.difference_update(EXAMS | set(SCHOOL))
    else:
        if elementary or (grade == "PRIMARY" and core and rank <= 2000):
            visible.difference_update(ADVANCED_EXAMS)
        if grade:
            visible.difference_update(tag for tag in SCHOOL if tag != grade)
    overlaps = [(earlier, later) for earlier, later in EXAM_PROGRESSION if earlier in visible and later in visible]
    if overlaps:
        evidence = {tag["tag_id"].upper(): {item["source_id"] for item in tag["evidence"]} for tag in entry["tags"]}
        # A single reference source can repeat a word at successive stages. Keep independently
        # sourced exam memberships, which remain useful when a learner explicitly selects them.
        for earlier, later in overlaps:
            if evidence.get(later) == {"ecdict_tags"} and "ecdict_tags" in evidence.get(earlier, ()):
                visible.discard(later)

    # For common or polysemous words a secondary marked sense is insufficient.
    # Specialist-only terms can keep a source marker when no ordinary definition competes with it.
    domain_codes = visible & DOMAIN_SIGNALS.keys()
    confirmed = REVIEWED_TERMS.get(word, set())
    if confirmed:
        visible.difference_update(domain_codes - confirmed)
    elif domain_codes:
        general_senses = [s["meaning_zh"] for s in entry["senses"]
                          if s["source_id"] == "ecdict" and not MARKER.match(s["meaning_zh"])]
        principal = general_senses[0] if general_senses else ""
        common = rank <= 7500 or grade is not None or core or any(code.startswith("CEFR_") for code in codes)
        for domain in domain_codes:
            if (word in FOUNDATION or word in POLYSEMY.get(domain, ())
                    or not DOMAIN_SIGNALS[domain].search(principal) and (principal or common)):
                visible.remove(domain)

    return visible | (confirmed & codes), confirmed - codes
