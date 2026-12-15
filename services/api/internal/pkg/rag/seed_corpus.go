package rag

import "github.com/red060324/kirastream/services/api/internal/domain"

func defaultCuratedCorpus() []IndexedAnime {
	const img = "https://proxy.redverse.top/img/pic/cover/l"
	return []IndexedAnime{
		{
			Anime:   domain.AnimeSummary{BgmID: 400602, Title: "葬送のフリーレン", TitleCn: "葬送的芙莉莲", CoverURL: img + "/13/c5/400602_ZI8Y9.jpg", AirDate: "2023-09-29", Rating: 8.6, RatingCount: 42000},
			Tags:    []string{"奇幻", "治愈", "公路", "旅行", "冒险", "精灵", "慢热", "感人", "高分神作"},
			Summary: "打倒魔王的勇者一行人之后的故事。长寿精灵魔法使芙莉莲踏上了解人类情感与回忆的慢热治愈公路冒险旅程。",
		},
		{
			Anime:   domain.AnimeSummary{BgmID: 328609, Title: "ぼっち・ざ・ろっく！", TitleCn: "孤独摇滚！", CoverURL: img + "/e2/e7/328609_2E222.jpg", AirDate: "2022-10-08", Rating: 8.4, RatingCount: 51000},
			Tags:    []string{"音乐", "乐队", "搞笑", "日常", "社恐", "轻音", "吉他", "校园", "治愈", "不刀"},
			Summary: "极度社恐的吉他少女后藤一里加入结束乐队，在Livehouse演奏与搞笑颜艺日常中逐渐成长的青春摇滚喜剧。",
		},
		{
			Anime:   domain.AnimeSummary{BgmID: 10380, Title: "Steins;Gate", TitleCn: "命运石之门", CoverURL: img + "/a9/79/10380_YwP4R.jpg", AirDate: "2011-04-05", Rating: 8.8, RatingCount: 68000},
			Tags:    []string{"科幻", "悬疑", "时间", "轮回", "烧脑", "智斗", "反转", "神作"},
			Summary: "中二大学生冈部伦太郎偶然发明了能向过去发送邮件的装置，卷入跨越世界线的时间轮回与硬核悬疑反转。",
		},
		{
			Anime:   domain.AnimeSummary{BgmID: 285666, Title: "Cyberpunk: Edgerunners", TitleCn: "赛博朋克：边缘行者", CoverURL: img + "/03/51/285666_0b323.jpg", AirDate: "2022-09-13", Rating: 8.3, RatingCount: 39000},
			Tags:    []string{"科幻", "赛博朋克", "动作", "战斗", "热血", "经费", "作画", "扳机社"},
			Summary: "夜之城街头少年大卫义体改装成为雇佣兵边缘行者，在霓虹与暴力交织的赛博都市上演极致视觉动作悲歌。",
		},
		{
			Anime:   domain.AnimeSummary{BgmID: 253, Title: "カウボーイビバップ", TitleCn: "星际牛仔", CoverURL: img + "/c2/4c/253_t3XWb.jpg", AirDate: "1998-04-03", Rating: 9.1, RatingCount: 31000},
			Tags:    []string{"科幻", "爵士", "音乐", "公路", "动作", "经典", "太空", "浪漫"},
			Summary: "赏金猎人斯派克驾驶飞船穿梭太阳系，在慵懒爵士乐与硬派打斗中交织浪漫与孤独的太空公路经典。",
		},
		{
			Anime:   domain.AnimeSummary{BgmID: 389772, Title: "ダンジョン飯", TitleCn: "迷宫饭", CoverURL: img + "/c5/8a/389772_88332.jpg", AirDate: "2024-01-04", Rating: 8.2, RatingCount: 28000},
			Tags:    []string{"奇幻", "冒险", "美食", "搞笑", "轻松", "不刀", "日常", "下饭", "群像"},
			Summary: "深入地下城营救妹妹的冒险小队决定就地取材烹饪魔物料理，轻松搞笑、下饭零刀子又设定严谨的奇幻美食冒险。",
		},
		{
			Anime:   domain.AnimeSummary{BgmID: 248175, Title: "かぐや様は告らせたい", TitleCn: "辉夜大小姐想让我告白", CoverURL: img + "/2a/f7/248175_22211.jpg", AirDate: "2019-01-12", Rating: 8.0, RatingCount: 44000},
			Tags:    []string{"恋爱", "搞笑", "校园", "智斗", "青春", "甜", "不刀", "喜剧"},
			Summary: "天才学生会会长与副会长彼此暗恋却死要面子，围绕如何让对方先告白展开爆笑高能头脑恋爱战。",
		},
		{
			Anime:   domain.AnimeSummary{BgmID: 364450, Title: "リコリス・リコイル", TitleCn: "莉可丽丝", CoverURL: img + "/65/19/364450_xx258.jpg", AirDate: "2022-07-02", Rating: 7.4, RatingCount: 35000},
			Tags:    []string{"动作", "日常", "搞笑", "战斗", "枪战", "轻百合", "美少女"},
			Summary: "表面是温馨咖啡厅、实则维护东京治安的少女特工搭档千束与泷奈，结合轻松日常互动与流畅枪战动作。",
		},
		{
			Anime:   domain.AnimeSummary{BgmID: 373247, Title: "薬屋のひとりごと", TitleCn: "药屋少女的呢喃", CoverURL: img + "/ec/57/424573_79K7b.jpg", AirDate: "2023-10-21", Rating: 8.0, RatingCount: 26000},
			Tags:    []string{"推理", "悬疑", "古风", "日常", "智商在线", "药学", "轻松", "大女主"},
			Summary: "出身花街的药师少女猫猫在后宫凭借敏锐观察力与药理毒物知识破解一桩桩离奇悬案，女主智商在线、节奏舒服。",
		},
		{
			Anime:   domain.AnimeSummary{BgmID: 326895, Title: "サマータイムレンダ", TitleCn: "夏日重现", CoverURL: img + "/d0/04/326895_2622f.jpg", AirDate: "2022-04-14", Rating: 7.8, RatingCount: 34000},
			Tags:    []string{"悬疑", "时间", "轮回", "智斗", "战斗", "智商在线", "烧脑", "海岛"},
			Summary: "慎平回到故乡海岛参加青梅竹马葬礼，卷入影子传说与死亡回溯轮回，主角与反派全程高智商博弈对决。",
		},
		{
			Anime:   domain.AnimeSummary{BgmID: 329906, Title: "SPY×FAMILY", TitleCn: "间谍过家家", CoverURL: img + "/91/48/329906_h5VDG.jpg", AirDate: "2022-04-09", Rating: 7.5, RatingCount: 40000},
			Tags:    []string{"搞笑", "日常", "家庭", "温馨", "治愈", "动作", "不刀", "下饭", "颜艺"},
			Summary: "顶尖间谍、杀手与读心术超能力小女孩阿尼亚为各自目的临时组成伪装家庭，温馨爆笑的全年龄解压下饭番。",
		},
		{
			Anime:   domain.AnimeSummary{BgmID: 302189, Title: "王様ランキング", TitleCn: "国王排名", CoverURL: img + "/39/7f/302189_16322.jpg", AirDate: "2021-10-14", Rating: 7.2, RatingCount: 25000},
			Tags:    []string{"奇幻", "冒险", "成长", "童话", "作画"},
			Summary: "天生失聪且瘦弱的小王子波吉与影子挚友卡克踏上冒险旅途，用勇气与善良证明自己的奇幻童话。",
		},
		{
			Anime:   domain.AnimeSummary{BgmID: 292970, Title: "無職転生 ～異世界行ったら本気だす～", TitleCn: "无职转生 ～到了异世界就拿出真本事～", CoverURL: img + "/28/7a/292970_mxMxx.jpg", AirDate: "2021-01-10", Rating: 8.0, RatingCount: 38000},
			Tags:    []string{"异世界", "奇幻", "冒险", "魔法", "成长", "作画", "经费", "公路"},
			Summary: "转生到剑与魔法异世界的鲁迪乌斯从婴儿开始重新学习魔法与人际羁绊，世界观宏大、电影级作画的异世界标杆。",
		},
		{
			Anime:   domain.AnimeSummary{BgmID: 140001, Title: "この素晴らしい世界に祝福を！", TitleCn: "为美好的世界献上祝福！", CoverURL: img + "/0a/2b/140001_f1F11.jpg", AirDate: "2016-01-13", Rating: 7.8, RatingCount: 36000},
			Tags:    []string{"异世界", "搞笑", "沙雕", "冒险", "日常", "不刀", "喜剧", "下饭"},
			Summary: "和真带着废柴女神阿库娅、爆裂魔法狂魔惠惠与抖M骑士达克妮斯在异世界插科打诨的反套路沙雕爆笑神作。",
		},
		{
			Anime:   domain.AnimeSummary{BgmID: 235130, Title: "ゆるキャン△", TitleCn: "摇曳露营△", CoverURL: img + "/18/bc/207195_3x3x3.jpg", AirDate: "2018-01-04", Rating: 8.3, RatingCount: 29000},
			Tags:    []string{"日常", "治愈", "露营", "旅行", "美食", "慢热", "轻松", "不刀", "风景"},
			Summary: "女高中生们在富士山脚下冬日露营、煮热腾腾火锅、看日出的极致松弛感慢节奏治愈日常。",
		},
		{
			Anime:   domain.AnimeSummary{BgmID: 211567, Title: "ヴァイオレット・エヴァーガーデン", TitleCn: "紫罗兰永恒花园", CoverURL: img + "/1e/e2/183878_Fef1o.jpg", AirDate: "2018-01-10", Rating: 7.7, RatingCount: 41000},
			Tags:    []string{"治愈", "感人", "催泪", "作画", "京阿尼", "旅行", "情感", "书信"},
			Summary: "曾作为战争兵器的少女薇尔莉特成为自动手记人偶代写书信，在旅途中理解“我爱你”真正含义的唯美催泪巨制。",
		},
		{
			Anime:   domain.AnimeSummary{BgmID: 317613, Title: "オッドタクシー", TitleCn: "奇巧计程车", CoverURL: img + "/1f/3d/325285_52f2f.jpg", AirDate: "2021-04-05", Rating: 8.6, RatingCount: 33000},
			Tags:    []string{"悬疑", "群像", "推理", "反转", "神作", "都市", "烧脑", "冷门神作"},
			Summary: "沉默寡言的海象出租车司机小户川与东京夜色中形形色色乘客交谈，多线叙事精密咬合引向震撼终极反转的悬疑神作。",
		},
		{
			Anime:   domain.AnimeSummary{BgmID: 240038, Title: "青春ブタ野郎はバニーガール先輩の夢を見ない", TitleCn: "青春猪头少年不会梦到兔女郎学姐", CoverURL: img + "/b9/45/240038_b5j7g.jpg", AirDate: "2018-10-03", Rating: 7.7, RatingCount: 37000},
			Tags:    []string{"恋爱", "校园", "青春", "奇幻", "智商在线", "感人", "纯爱"},
			Summary: "情商与智商双在线的梓川咲太在图书馆遇到野生兔女郎学姐樱岛麻衣，逐一解开思春期症候群心结的青春恋爱佳作。",
		},
		{
			Anime:   domain.AnimeSummary{BgmID: 425998, Title: "負けヒロインが多すぎる！", TitleCn: "败犬女主太多了！", CoverURL: img + "/a3/5d/464376_NsZRw.jpg", AirDate: "2024-07-13", Rating: 8.1, RatingCount: 27000},
			Tags:    []string{"校园", "青春", "搞笑", "恋爱", "日常", "作画", "轻松", "不刀"},
			Summary: "自诩背景板的温水和彦意外成为三位失恋“败犬女主”的倾诉挚友，作画精良、青春气息满溢的反套路校园喜剧。",
		},
		{
			Anime:   domain.AnimeSummary{BgmID: 428735, Title: "BanG Dream! It's MyGO!!!!!", TitleCn: "BanG Dream! It's MyGO!!!!!", CoverURL: img + "/77/c3/428735_1v11v.jpg", AirDate: "2023-06-29", Rating: 8.2, RatingCount: 45000},
			Tags:    []string{"音乐", "乐队", "青春", "剧情", "群像", "情感", "扭曲", "神回"},
			Summary: "五位各怀心事与创伤的少女在重力拉扯与真情碰撞中组建迷子乐队，台词密度与情感张力拉满的现象级乐队番。",
		},
		{
			Anime:   domain.AnimeSummary{BgmID: 431767, Title: "ガールズバンドクライ", TitleCn: "GIRLS BAND CRY", CoverURL: img + "/f2/1a/431767_x5x5x.jpg", AirDate: "2024-04-05", Rating: 8.0, RatingCount: 29000},
			Tags:    []string{"音乐", "乐队", "摇滚", "热血", "青春", "成长", "3D作画"},
			Summary: "辍学独闯川崎的倔强少女井芹仁菜与街头吉他手河原木桃香竖起中指对抗虚伪世界的高燃摇滚乐队物语。",
		},
		{
			Anime:   domain.AnimeSummary{BgmID: 158146, Title: "モブサイコ100", TitleCn: "灵能百分百", CoverURL: img + "/2b/85/158146_37222.jpg", AirDate: "2016-07-11", Rating: 8.3, RatingCount: 34000},
			Tags:    []string{"热血", "战斗", "作画", "经费", "搞笑", "成长", "治愈", "超能力", "骨头社"},
			Summary: "拥有毁天灭地超能力却只想过普通青春的少年影山茂夫，在人生导师灵幻新隆陪伴下温柔成长的顶级作画神作。",
		},
		{
			Anime:   domain.AnimeSummary{BgmID: 1428, Title: "鋼の錬金術師 FULLMETAL ALCHEMIST", TitleCn: "钢之炼金术师 FULLMETAL ALCHEMIST", CoverURL: img + "/06/63/1428_xwk32.jpg", AirDate: "2009-04-05", Rating: 9.0, RatingCount: 49000},
			Tags:    []string{"奇幻", "冒险", "战斗", "热血", "群像", "智商在线", "神作", "经典"},
			Summary: "爱德华与阿尔冯斯兄弟为找回失去的身体踏上寻找贤者之石的旅途，零尿点群像叙事与等价交换哲思的少年漫巅峰。",
		},
		{
			Anime:   domain.AnimeSummary{BgmID: 55770, Title: "進撃の巨人", TitleCn: "进击的巨人", CoverURL: img + "/78/c9/55770_HsJfh.jpg", AirDate: "2013-04-06", Rating: 8.5, RatingCount: 58000},
			Tags:    []string{"热血", "战斗", "悬疑", "奇幻", "黑暗", "史诗", "反转", "配乐"},
			Summary: "被高墙围困的人类面对吞噬一切的巨人展开绝死抗争，层层揭开世界残酷真相的史诗级暗黑幻想巨作。",
		},
		{
			Anime:   domain.AnimeSummary{BgmID: 263750, Title: "鬼滅の刃", TitleCn: "鬼灭之刃", CoverURL: img + "/35/2c/245665_5an54.jpg", AirDate: "2019-04-06", Rating: 7.6, RatingCount: 47000},
			Tags:    []string{"热血", "战斗", "作画", "经费", "奇幻", "冒险", "剑戟", "飞碟社"},
			Summary: "善良少年灶门炭治郎为了让变成鬼的妹妹祢豆子变回人类加入鬼杀队，飞碟社顶级光影经费燃烧的王道热血战斗番。",
		},
		{
			Anime:   domain.AnimeSummary{BgmID: 386809, Title: "呪術廻戦 懐玉・玉折／渋谷事変", TitleCn: "咒术回战 第二季", CoverURL: img + "/f2/8e/374252_622x2.jpg", AirDate: "2023-07-06", Rating: 7.5, RatingCount: 24000},
			Tags:    []string{"战斗", "热血", "动作", "作画", "经费", "奇幻", "现代"},
			Summary: "五条悟与夏油杰高专青春往事以及涩谷事变连续高强度咒术死斗，现代动作分镜与打戏作画极具视觉冲击。",
		},
		{
			Anime:   domain.AnimeSummary{BgmID: 217300, Title: "メイドインアビス", TitleCn: "来自深渊", CoverURL: img + "/c3/8a/203526_b2P1F.jpg", AirDate: "2017-07-07", Rating: 8.4, RatingCount: 33000},
			Tags:    []string{"奇幻", "冒险", "探险", "黑暗", "致郁", "配乐", "世界观"},
			Summary: "孤儿莉可与机器人雷格向深不见底的巨大秘境深渊潜行，童话画风下藏着壮丽生态与残酷上升诅咒的硬核探险神作。",
		},
		{
			Anime:   domain.AnimeSummary{BgmID: 120925, Title: "Re:ゼロから始める異世界生活", TitleCn: "Re：从零开始的异世界生活", CoverURL: img + "/cb/63/140001_re0.jpg", AirDate: "2016-04-03", Rating: 7.6, RatingCount: 43000},
			Tags:    []string{"异世界", "时间", "轮回", "悬疑", "奇幻", "成长", "情感"},
			Summary: "穿越异世界的菜月昴唯一的能力是死后时间回溯，在绝望死亡轮回中咬牙拯救同伴的异世界悬疑轮回代表作。",
		},
		{
			Anime:   domain.AnimeSummary{BgmID: 208908, Title: "ハイキュー!! TO THE TOP", TitleCn: "排球少年！！", CoverURL: img + "/91/d8/84171_5Kp6l.jpg", AirDate: "2014-04-06", Rating: 8.6, RatingCount: 36000},
			Tags:    []string{"运动", "热血", "青春", "群像", "排球", "成长", "不刀", "励志"},
			Summary: "小个子日向翔阳与天才二传手影山飞雄在乌野排球部并肩腾飞，没有超能力却燃到热泪盈眶的写实运动群像神作。",
		},
		{
			Anime:   domain.AnimeSummary{BgmID: 262943, Title: "風が強く吹いている", TitleCn: "强风吹拂", CoverURL: img + "/25/b5/248154_D8z6D.jpg", AirDate: "2018-10-02", Rating: 8.4, RatingCount: 30000},
			Tags:    []string{"运动", "青春", "群像", "励志", "治愈", "跑步", "大学"},
			Summary: "十名性格迥异的大学生被半哄半骗凑齐竹青庄田径队，向箱根驿传长跑极限发起挑战的纯粹热血青春物语。",
		},
		{
			Anime:   domain.AnimeSummary{BgmID: 225604, Title: "宇宙よりも遠い場所", TitleCn: "比宇宙更远的地方", CoverURL: img + "/08/16/218711_5Z5t1.jpg", AirDate: "2018-01-02", Rating: 8.5, RatingCount: 32000},
			Tags:    []string{"青春", "旅行", "冒险", "治愈", "励志", "感人", "公路", "南极"},
			Summary: "四名女高中生鼓起勇气打破平庸日常、奔赴世界尽头南极大陆的青春励志公路神作，每一集都充满奔跑的力量。",
		},
		{
			Anime:   domain.AnimeSummary{BgmID: 9717, Title: "魔法少女まどか☆マギカ", TitleCn: "魔法少女小圆", CoverURL: img + "/cb/57/9717_sAVag.jpg", AirDate: "2011-01-06", Rating: 8.8, RatingCount: 52000},
			Tags:    []string{"奇幻", "悬疑", "时间", "轮回", "黑暗", "反转", "神作", "虚渊玄"},
			Summary: "打破传统魔法少女温馨表象，以希望与绝望相生及时间轮回救赎重塑业界格局的暗黑奇幻神作。",
		},
		{
			Anime:   domain.AnimeSummary{BgmID: 3774, Title: "日常", TitleCn: "日常", CoverURL: img + "/58/2d/9912_LZML8.jpg", AirDate: "2011-04-02", Rating: 8.6, RatingCount: 34000},
			Tags:    []string{"搞笑", "日常", "沙雕", "校园", "作画", "京阿尼", "轻松", "不刀", "下饭"},
			Summary: "京都动画用剧场版级奢华作画演绎女高中生、博士与机器人的无厘头冷幽默脱线日常，随时点开一集都能笑出声。",
		},
		{
			Anime:   domain.AnimeSummary{BgmID: 18624, Title: "氷菓", TitleCn: "冰菓", CoverURL: img + "/cd/38/27364_B4x3N.jpg", AirDate: "2012-04-22", Rating: 8.4, RatingCount: 48000},
			Tags:    []string{"日常", "推理", "校园", "青春", "恋爱", "京阿尼", "作画", "慢热", "智商在线"},
			Summary: "奉行节能主义的折木奉太郎在好奇心少女千反田爱瑠的目光下破解古典部日常微推理谜题，光影分镜极尽细腻。",
		},
		{
			Anime:   domain.AnimeSummary{BgmID: 100444, Title: "四月は君の嘘", TitleCn: "四月是你的谎言", CoverURL: img + "/ec/c7/100444_yQ92G.jpg", AirDate: "2014-10-09", Rating: 8.0, RatingCount: 46000},
			Tags:    []string{"音乐", "恋爱", "青春", "催泪", "感人", "校园", "钢琴"},
			Summary: "听不见琴声的钢琴神童有马公生邂逅自由奔放的小提琴少女宫园薰，在古典乐章中重拾色彩的春日催泪恋曲。",
		},
		{
			Anime:   domain.AnimeSummary{BgmID: 876, Title: "CLANNAD ～AFTER STORY～", TitleCn: "CLANNAD ～AFTER STORY～", CoverURL: img + "/67/d1/876_dCfrd.jpg", AirDate: "2008-10-02", Rating: 9.1, RatingCount: 45000},
			Tags:    []string{"恋爱", "家庭", "催泪", "感人", "治愈", "成长", "京阿尼", "神作"},
			Summary: "走出校园步入社会与家庭生活，深刻描绘亲情、爱情与人生悲欢的人生级催泪神作。",
		},
		{
			Anime:   domain.AnimeSummary{BgmID: 265, Title: "新世紀エヴァンゲリオン", TitleCn: "新世纪福音战士", CoverURL: img + "/e5/69/265_Z5Uou.jpg", AirDate: "1995-10-04", Rating: 8.9, RatingCount: 48000},
			Tags:    []string{"科幻", "机甲", "心理", "哲学", "战斗", "神作", "经典"},
			Summary: "十四岁少年碇真嗣驾驶初号机迎战使徒，在末世机甲战斗中深度剖析人心隔阂与自我认同的里程碑巨作。",
		},
		{
			Anime:   domain.AnimeSummary{BgmID: 770, Title: "天元突破グレンラガン", TitleCn: "天元突破 红莲螺岩", CoverURL: img + "/4e/a0/770_Evr7z.jpg", AirDate: "2007-04-01", Rating: 8.8, RatingCount: 33000},
			Tags:    []string{"热血", "机甲", "战斗", "燃", "冒险", "作画", "科幻", "神作"},
			Summary: "从地底村庄一路钻破苍穹直抵银河系宇宙大战，把少年热血与浪漫燃度推向极致的超级系机甲巅峰。",
		},
		{
			Anime:   domain.AnimeSummary{BgmID: 793, Title: "コードギアス 反逆のルルーシュ", TitleCn: "Code Geass 反叛的鲁路修", CoverURL: img + "/da/8c/793_lSWLw.jpg", AirDate: "2006-10-05", Rating: 8.4, RatingCount: 46000},
			Tags:    []string{"智斗", "机甲", "科幻", "复仇", "反转", "智商在线", "神结局"},
			Summary: "流亡皇子鲁路修获得绝对服从之王的力量，以黑暗英雄Zero之名掀起颠覆帝国的高智商棋局与史诗终章。",
		},
		{
			Anime:   domain.AnimeSummary{BgmID: 386195, Title: "【推しの子】", TitleCn: "我推的孩子", CoverURL: img + "/2f/44/386195_cc1c1.jpg", AirDate: "2023-04-12", Rating: 7.5, RatingCount: 42000},
			Tags:    []string{"悬疑", "偶像", "演艺圈", "复仇", "转生", "剧情"},
			Summary: "转生为传奇偶像星野爱双胞胎子女的阿库亚与露比，踏入光鲜与残酷并存的演艺圈追查幕后真凶。",
		},
		{
			Anime:   domain.AnimeSummary{BgmID: 444557, Title: "ダンダダン", TitleCn: "胆大党", CoverURL: img + "/5b/92/467461_HHw4K.jpg", AirDate: "2024-10-03", Rating: 8.0, RatingCount: 25000},
			Tags:    []string{"战斗", "搞笑", "奇幻", "恋爱", "作画", "经费", "都市怪谈", "热血"},
			Summary: "相信幽灵的辣妹绫濑桃与相信外星人的宅男高仓健联手暴打怪异，高速狂野作画与纯情爆笑恋爱化学反应拉满。",
		},
		{
			Anime:   domain.AnimeSummary{BgmID: 290980, Title: "チ。―地球の運動について―", TitleCn: "地。-关于地球的运动-", CoverURL: img + "/8c/2b/389474_chikyu.jpg", AirDate: "2024-10-05", Rating: 8.1, RatingCount: 21000},
			Tags:    []string{"历史", "悬疑", "哲学", "智斗", "星空", "剧情", "群像", "深刻"},
			Summary: "十五世纪欧洲异端审问高压之下，一代代学者堵上性命传承日心说真理火种的硬核思想史诗。",
		},
		{
			Anime:   domain.AnimeSummary{BgmID: 24790, Title: "男子高校生の日常", TitleCn: "男子高中生的日常", CoverURL: img + "/c2/ab/24790_40774.jpg", AirDate: "2012-01-09", Rating: 8.2, RatingCount: 35000},
			Tags:    []string{"搞笑", "沙雕", "校园", "日常", "轻松", "不刀", "下饭", "喜剧"},
			Summary: "文学少女与晚风、勇者中二幻想等密集爆笑名场面连发，最纯粹无脑快乐的男高沙雕日常喜剧。",
		},
		{
			Anime:   domain.AnimeSummary{BgmID: 192252, Title: "斉木楠雄のΨ難", TitleCn: "齐木楠雄的灾难", CoverURL: img + "/b0/61/182301_3b7J3.jpg", AirDate: "2016-07-04", Rating: 8.1, RatingCount: 33000},
			Tags:    []string{"搞笑", "超能力", "校园", "日常", "沙雕", "轻松", "不刀", "下饭"},
			Summary: "无所不能的超能力高中生齐木楠雄只想低调吃咖啡果冻，却每天被一群奇葩同学强行拉进高语速吐槽漩涡。",
		},
		{
			Anime:   domain.AnimeSummary{BgmID: 278826, Title: "天国大魔境", TitleCn: "天国大魔境", CoverURL: img + "/11/22/404804_tgdmj.jpg", AirDate: "2023-04-01", Rating: 8.1, RatingCount: 26000},
			Tags:    []string{"科幻", "废土", "悬疑", "公路", "冒险", "烧脑", "作画", "双线叙事"},
			Summary: "破败废土上寻找天国的少年少女公路冒险，与封闭学园中孩子们的秘密双线交织，伏笔草蛇灰线的末世科幻佳作。",
		},
	}
}
