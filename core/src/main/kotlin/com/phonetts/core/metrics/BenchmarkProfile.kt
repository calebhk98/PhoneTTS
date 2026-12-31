package com.phonetts.core.metrics

import com.phonetts.core.engine.SynthesisParams
import com.phonetts.core.model.ModelDescriptor
import java.util.Locale

data class BenchmarkProfile(
    val sampleLanguage: String,
    val selectedLanguage: String?,
    val text: String,
    val minimumAudioSeconds: Double,
) {
    val id: String get() =
        "v2/$sampleLanguage/" +
            when {
                selectedLanguage == null -> "unknown-locale"
                languageCode(selectedLanguage) != sampleLanguage -> "fallback"
                else -> "matched"
            }

    companion object {
        const val ENGLISH =
            "The quick brown fox jumps over the lazy dog. " +
                "Pack my box with five dozen liquor jugs. " +
                "The five boxing wizards jump quickly."

        private const val MINIMUM_AUDIO_SECONDS = 0.8

        private val passages =
            mapOf(
                "en" to ENGLISH,
                "ar" to "في الصباح خرجت ليلى إلى الحديقة. " +
                    "جلست قرب الشجرة تقرأ كتابًا. ثم عادت إلى البيت قبل غروب الشمس.",
                "ja" to "朝早く、駅まで歩いて行きました。公園では小鳥が鳴いていました。帰りに本屋で新しい本を買いました。",
                "zh" to "清晨，我沿着小路走到河边。几只小鸟在树上唱歌。回家之前，我在书店买了一本新书。",
                "ko" to "아침 일찍 공원까지 걸어갔습니다. 나무 위에서 작은 새들이 노래했습니다. 집에 돌아오기 전에 책을 한 권 샀습니다.",
                "es" to "Por la mañana caminé hasta el parque. " +
                    "Los pájaros cantaban en los árboles. Compré un libro antes de volver a casa.",
                "fr" to "Ce matin, je suis allé au parc à pied. " +
                    "Les oiseaux chantaient dans les arbres. Avant de rentrer, j'ai acheté un livre.",
                "de" to "Am Morgen ging ich zu Fuß in den Park. " +
                    "In den Bäumen sangen kleine Vögel. Vor dem Heimweg kaufte ich ein Buch.",
                "it" to "La mattina sono andata al parco a piedi. " +
                    "Gli uccelli cantavano sugli alberi. Prima di tornare a casa ho comprato un libro.",
                "pt" to "De manhã fui a pé até ao parque. " +
                    "Os pássaros cantavam nas árvores. Antes de voltar para casa, comprei um livro.",
                "ru" to "Утром я пошла пешком в парк. " +
                    "На деревьях пели маленькие птицы. Перед возвращением домой я купила книгу.",
                "hi" to "सुबह मैं पैदल पार्क तक गई। पेड़ों पर छोटी चिड़ियाँ गा रही थीं। " +
                    "घर लौटने से पहले मैंने एक किताब खरीदी।",
                "bg" to "Сутринта отидох пеша до парка. Птиците пееха по дърветата. После си купих книга.",
                "cs" to "Ráno jsem šla pěšky do parku. Na stromech zpívali ptáci. Cestou domů jsem si koupila knihu.",
                "da" to "Om morgenen gik jeg hen til parken. Fuglene sang i træerne. Jeg købte en bog på vejen hjem.",
                "el" to "Το πρωί πήγα με τα πόδια στο " +
                    "πάρκο. Τα πουλιά τραγουδούσαν στα δέντρα. Έπειτα αγόρασα ένα βιβλίο.",
                "et" to "Hommikul kõndisin parki. Linnud laulsid puude otsas. Koduteel ostsin raamatu.",
                "fi" to "Aamulla kävelin puistoon. Linnut lauloivat puissa. Kotimatkalla ostin kirjan.",
                "hr" to "Ujutro sam prošetala do parka. Ptice su pjevale na drveću. Na putu kući kupila sam knjigu.",
                "hu" to "Reggel elsétáltam a parkba. A madarak a fákon énekeltek. Hazafelé vettem egy könyvet.",
                "id" to "Pagi itu saya berjalan ke taman. " +
                    "Burung-burung berkicau di pepohonan. Dalam perjalanan pulang saya membeli buku.",
                "lt" to "Ryte nuėjau į parką. Medžiuose čiulbėjo paukščiai. Pakeliui namo nusipirkau knygą.",
                "lv" to "No rīta aizgāju uz parku. Kokos dziedāja putni. Pa ceļam uz mājām nopirku grāmatu.",
                "nl" to "In de ochtend liep ik naar het park. " +
                    "De vogels zongen in de bomen. Op weg naar huis kocht ik een boek.",
                "pl" to "Rano poszłam pieszo do parku. Ptaki śpiewały na drzewach. W drodze do domu kupiłam książkę.",
                "ro" to "Dimineața am mers pe jos până în parc. " +
                    "Păsările cântau în copaci. În drum spre casă am cumpărat o carte.",
                "sk" to "Ráno som išla pešo do parku. Na stromoch spievali vtáky. Cestou domov som si kúpila knihu.",
                "sl" to "Zjutraj sem se sprehodila do " +
                    "parka. Ptice so pele na drevesih. Na poti domov sem kupila knjigo.",
                "sv" to "På morgonen gick jag till parken. Fåglarna sjöng i träden. På vägen hem köpte jag en bok.",
                "tr" to "Sabah parka kadar yürüdüm. Ağaçlarda kuşlar ötüyordu. Eve dönerken bir kitap aldım.",
                "uk" to "Уранці я пішла до парку. На деревах співали пташки. Дорогою додому я купила книжку.",
                "vi" to "Buổi sáng, tôi đi bộ đến công viên. " +
                    "Chim hót trên cành cây. Trên đường về nhà, tôi mua một cuốn sách.",
                "ca" to "Al matí vaig anar a peu fins al parc. " +
                    "Els ocells cantaven als arbres. De camí a casa vaig comprar un llibre.",
                "no" to "Om morgenen gikk jeg til parken. Fuglene sang i trærne. På vei hjem kjøpte jeg en bok.",
                "fa" to "صبح پیاده به پارک رفتم. پرنده‌ها روی درخت‌ها آواز می‌خواندند. در راه برگشت یک کتاب خریدم.",
                "he" to "בבוקר הלכתי ברגל לפארק. הציפורים שרו על העצים. בדרך הביתה קניתי ספר.",
                "th" to "เช้าวันนี้ฉันเดินไปสวนสาธารณะ " +
                    "นกตัวเล็กร้องเพลงอยู่บนต้นไม้ ก่อนกลับบ้านฉันซื้อหนังสือหนึ่งเล่ม",
            )

        fun forModel(model: ModelDescriptor): BenchmarkProfile {
            val params = SynthesisParams(model.parameters.associate { it.id to it.default })
            return forVoice(model, model.defaultVoiceId, params)
        }

        fun forVoice(
            model: ModelDescriptor,
            voiceId: String,
            params: SynthesisParams,
        ): BenchmarkProfile {
            val context = SynthesisContext.of(model, voiceId, SynthesisOperation.BENCHMARK, params)
            val locale =
                context.language?.takeUnless {
                    languageCode(it) in setOf("", "und", "mul", "na", "unknown", "zxx")
                }
            val sampleLanguage = locale?.let(::languageCode)?.takeIf(passages::containsKey) ?: "en"
            val text = passages.getValue(sampleLanguage)
            return BenchmarkProfile(sampleLanguage, locale, text, MINIMUM_AUDIO_SECONDS)
        }

        private val languageAliases =
            mapOf(
                "ara" to "ar", "arb" to "ar", "jpn" to "ja", "eng" to "en", "zho" to "zh", "cmn" to "zh",
                "kor" to "ko", "spa" to "es", "fra" to "fr", "fre" to "fr", "deu" to "de", "ger" to "de",
                "ita" to "it", "por" to "pt", "rus" to "ru", "hin" to "hi", "nob" to "no", "nb" to "no",
                "bul" to "bg", "ces" to "cs", "cze" to "cs", "dan" to "da", "ell" to "el", "gre" to "el",
                "est" to "et", "fin" to "fi", "hrv" to "hr", "hun" to "hu", "ind" to "id", "lit" to "lt",
                "lav" to "lv", "nld" to "nl", "dut" to "nl", "pol" to "pl", "ron" to "ro", "rum" to "ro",
                "slk" to "sk", "slo" to "sk", "slv" to "sl", "swe" to "sv", "tur" to "tr", "ukr" to "uk",
                "vie" to "vi", "cat" to "ca", "fas" to "fa", "per" to "fa", "heb" to "he", "iw" to "he", "tha" to "th",
            )

        fun languageCode(locale: String): String {
            val base = locale.trim().lowercase(Locale.ROOT).substringBefore('-').substringBefore('_')
            return languageAliases[base] ?: base
        }
    }
}
