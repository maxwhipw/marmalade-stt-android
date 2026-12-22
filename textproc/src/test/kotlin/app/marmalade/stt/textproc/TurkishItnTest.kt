package app.marmalade.stt.textproc

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.fail

/** Table-driven tests for [TurkishItn] (#181): each pair is input → expected output. */
class TurkishItnTest {
    private fun run(vararg cases: Pair<String, String>) {
        val failures = cases.mapNotNull { (input, expected) ->
            val actual = TurkishItn.apply(input)
            if (actual == expected) null else "<$input>: expected <$expected> but was <$actual>"
        }
        if (failures.isNotEmpty()) fail("${failures.size} of ${cases.size} failed:\n" + failures.joinToString("\n"))
    }

    /**
     * The Turkish streaming Zipformer's own text (FLEURS tr test, 640 ms export, #181): lower case,
     * no punctuation, numbers spelled out. Misheard words are kept as it wrote them.
     */
    @Test fun zipformerFleursOutputs() = run(
        "rüzgar saatte yetmiş kilometreye ulaşıyor" to "rüzgar saatte 70 kilometreye ulaşıyor",
        "haiti bin sekiz yüzlerden beri" to "haiti 1800'lerden beri",
        "asinsioonun bin beş yüz otuz yedide kurulmasından" to "asinsioonun 1537'de kurulmasından",
        "dört yüz üç numaralı skot horp otobüsü" to "403 numaralı skot horp otobüsü",
        "fbın on yetkilisini" to "fbın 10 yetkilisini",
        "ve kırk binin biraz altında bir nüfusa" to "ve 40.000'in biraz altında bir nüfusa",
        "temmuz iki bin yirmiye kadar uzamaz" to "temmuz 2020'ye kadar uzamaz",
        "yangını gece on bir otuz beşte söndürdü" to "yangını gece 11:35'te söndürdü",
        "toplam yüz on yedi kayakçının kırk beşi yarışta" to "toplam 117 kayakçının 45'i yarışta",
        "bir gecete yüz elli ila iki yüz kopya" to "bir gecete 150 ila 200 kopya",
        "suyun tam yüzde yirmisi amazondan geliyor" to "suyun tam %20'si amazondan geliyor",
        "sekiz yüz binden fazla askerin" to "800.000'den fazla askerin",
        "sarsıntı altı nokta beş büyüklüğü" to "sarsıntı 6.5 büyüklüğü",
        "on üç koloni" to "13 koloni",
        // Stays: "beş", "bir" and "yedi" alone, a range, a pair with no "saat" before it.
        "spring boks için beş maçlık bir mağlubiyet serisi" to "spring boks için beş maçlık bir mağlubiyet serisi",
        "yaklaşık bir dakika sonra" to "yaklaşık bir dakika sonra",
        "ait yedi gemi gövde gösterisi" to "ait yedi gemi gövde gösterisi",
        "güçlü bir insanın beş katı kuvvetle" to "güçlü bir insanın beş katı kuvvetle",
        "gidenler altı otuz ile yedi otuz arası kalkar" to "gidenler altı otuz ile yedi otuz arası kalkar",
        "bu da altı altıya gelindikten sonra" to "bu da altı altıya gelindikten sonra",
    )

    @Test fun cardinals() = run(
        "on" to "10",
        "on gün sonra" to "10 gün sonra",
        "yirmi üç" to "23",
        "doksan dokuz" to "99",
        "yüz yirmi üç" to "123",
        "beş yüz" to "500",
        "iki yüz kırk dokuz" to "249",
        "bin dokuz yüz altmış yedi" to "1967",
        "iki bin yirmi altı" to "2026",
        "bin" to "bin",
        "yüz bin" to "100.000",
        "on iki bin üç yüz" to "12.300",
        "otuz bin benekli" to "30.000 benekli",
        "iki milyon beş yüz bin" to "2.500.000",
        "Yirmi Bir" to "21",
        "on bir, on iki" to "11, 12",
        "o on beş yaşında" to "o 15 yaşında",
        "(on yedi)" to "(17)",
        "İki bin" to "2000",
    )

    @Test fun scales() = run(
        "bir milyon" to "1 milyon",
        "üç yüz milyon kişi" to "300 milyon kişi",
        "iki milyar" to "2 milyar",
        "beş milyonluk nüfus" to "5 milyonluk nüfus",
        "iki buçuk milyon" to "2,5 milyon",
        "üç virgül beş milyar" to "3,5 milyar",
        "milyonlarca insan" to "milyonlarca insan",
        "binlerce kuş" to "binlerce kuş",
        "yüzlerce yıl" to "yüzlerce yıl",
    )

    /** The conservative rule: a word that may not be a number stays a word. */
    @Test fun smallNumbersStayWords() = run(
        "bir gün" to "bir gün",
        "bir kilometre yürüdük" to "bir kilometre yürüdük",
        "iki kişi geldi" to "iki kişi geldi",
        "üç gün" to "üç gün",
        "yemeği yedi" to "yemeği yedi",
        "masanın altı" to "masanın altı",
        "denizde yüz" to "denizde yüz",
        "ata bin" to "ata bin",
        "yüz yüze" to "yüz yüze",
        "bu yüzden geldim" to "bu yüzden geldim",
        "ikisi de" to "ikisi de",
        "biri geldi" to "biri geldi",
        "ikinci kez" to "ikinci kez",
        "sıfırdan başladı" to "sıfırdan başladı",
        "sıfır" to "sıfır",
        "iki yüzlü bir adam" to "iki yüzlü bir adam",
        "iki bina" to "iki bina",
        "bir virgül koy" to "bir virgül koy",
        "kapı bir anda açıldı" to "kapı bir anda açıldı",
        "saat bir saat geri" to "saat bir saat geri",
        "üç beş kuruş" to "üç beş kuruş",
        // From the review: months that are words, a lone "bin"/"yüz" before a pronoun, label words before pronouns.
        "bir martı gördüm" to "bir martı gördüm",
        "üç martı uçuyordu" to "üç martı uçuyordu",
        "bir aralık uyumuşum" to "bir aralık uyumuşum",
        "otobüse bin ona söyle" to "otobüse bin ona söyle",
        "bu yüz onun yüzü" to "bu yüz onun yüzü",
        "bin onlarla git" to "bin onlarla git",
        "otobüse bin bir saat sürer" to "otobüse bin bir saat sürer",
        "bu oda onun" to "bu oda onun",
        "oda ona ait" to "oda ona ait",
        "kapı onlara açıldı" to "kapı onlara açıldı",
        "kapı birine çarptı" to "kapı birine çarptı",
        "sayfa altı notları" to "sayfa altı notları",
        "on binlerce kişi" to "on binlerce kişi",
    )

    /** "on" is ten; with a suffix it is the pronoun "o". */
    @Test fun onPronoun() = run(
        "onlar geldi" to "onlar geldi",
        "onu gördüm" to "onu gördüm",
        "ona söyle" to "ona söyle",
        "onun evi" to "onun evi",
        "ondan sonra" to "ondan sonra",
        "onuncu yıl" to "10'uncu yıl",
        "on kişi" to "10 kişi",
        "iki bin onda" to "2010'da",
        "saat onda" to "saat 10'da",
    )

    @Test fun suffixes() = run(
        "yetmişten fazla" to "70'ten fazla",
        "bin sekiz yüzlerden beri" to "1800'lerden beri",
        "bin dokuz yüz altmış yedide" to "1967'de",
        "iki bin dokuzdan itibaren" to "2009'dan itibaren",
        "kırk beşi yarışta" to "45'i yarışta",
        "yirmili yaşlarda" to "20'li yaşlarda",
        "bin dokuz yüz yirmilerde" to "1920'lerde",
        "bin dokuz yüz altmışlar boyunca" to "1960'lar boyunca",
        "kırk binin biraz" to "40.000'in biraz",
        "iki bin yirmiye kadar" to "2020'ye kadar",
        "dört yüz dörde" to "404'e",
        "doksandaki" to "90'daki",
        "yirmisinde" to "20'sinde",
    )

    @Test fun ordinals() = run(
        "yirmi birinci yüzyıl" to "21'inci yüzyıl",
        "yirminci yüzyıl" to "20'nci yüzyıl",
        "otuzuncu" to "30'uncu",
        "kırkıncı" to "40'ıncı",
        "yüz yirmi dördüncü" to "124'üncü",
        "on altıncı" to "16'ncı",
        "birinci" to "birinci",
        "dördüncü" to "dördüncü",
    )

    @Test fun context() = run(
        "beş kilometre" to "5 kilometre",
        "yaklaşık yetmiş kilometre uzak" to "yaklaşık 70 kilometre uzak",
        "altı inçlik" to "6 inçlik",
        "dört numaralı" to "4 numaralı",
        "üç dolar" to "3 dolar",
        "sayfa yedi" to "sayfa 7",
        "saat beşte" to "saat 5'te",
        "saat dokuz" to "saat 9",
        "eksi beş derece" to "-5 derece",
        "eksi bir" to "-1",
        "üç mayıs" to "3 mayıs",
        "bir mayısta" to "1 mayısta",
        "on beş ağustos" to "15 ağustos",
        "üç martta" to "3 martta",
        "beş aralık" to "5 aralık",
        "saat altı" to "saat 6",
        "saat onu geçti" to "saat 10'u geçti",
        "sayfa altı" to "sayfa altı",
        "eksi yüzde iki" to "eksi %2",
        "eksi yüzde 2" to "eksi yüzde 2",
    )

    @Test fun percentAndDecimals() = run(
        "yüzde on" to "%10",
        "yüzde bir" to "%1",
        "yüzde yüz" to "%100",
        "yüzde elli beşi" to "%55'i",
        "yüzde yirmisi" to "%20'si",
        "yüzde üç virgül beş" to "%3,5",
        "yüzde iki buçuk" to "%2,5",
        "üç virgül beş" to "3,5",
        "sıfır virgül beş" to "0,5",
        "sıfır virgül sıfır beş" to "0,05",
        "bir virgül iki" to "1,2",
        "altı virgül beş büyüklüğünde" to "6,5 büyüklüğünde",
        "üç virgül on dört" to "3,14",
        "iki buçuk kilo" to "2,5 kilo",
        "iki buçuk saat" to "iki buçuk saat",
        "on iki buçuk" to "on iki buçuk",
        "altı nokta beş büyüklüğü" to "6.5 büyüklüğü",
        "sekiz yüz iki nokta on bir" to "802.11",
        "iki nokta üst üste" to "iki nokta üst üste",
        "üç nokta koy" to "üç nokta koy",
    )

    @Test fun times() = run(
        "saat dokuz otuz" to "saat 9:30",
        "saat on iki kırk beşte" to "saat 12:45'te",
        "gece on bir otuz beşte söndürdü" to "gece 11:35'te söndürdü",
        "saat üç buçukta" to "saat 3:30'da",
        "saat bir buçuk" to "saat 1:30",
        "sabah yedi otuz" to "sabah 7:30",
        "akşam iki kişi geldi" to "akşam iki kişi geldi",
        "sabah beş on dakika yürüdüm" to "sabah beş on dakika yürüdüm",
        "gece on on beş dakika" to "gece on on beş dakika",
        "saat dokuz on dakika" to "saat dokuz on dakika",
    )

    @Test fun ranges() = run(
        "beş on dakika" to "beş on dakika",
        "on on beş gün" to "on on beş gün",
        "yirmi otuz kişi" to "yirmi otuz kişi",
        "iki üç gün" to "iki üç gün",
        "yüz on iki kırk beş" to "112 45",
    )

    /** "25 each" is one number, written as words (#299). */
    @Test fun distributivesStayWords() = run(
        "yirmi beşer lira verdik" to "yirmi beşer lira verdik",
        "on beşer dakika" to "on beşer dakika",
        "yüz yirmi beşer" to "yüz yirmi beşer",
        "iki yüzer lira" to "iki yüzer lira",
        "on biner lira" to "on biner lira",
        "otuz ikişer kişi" to "otuz ikişer kişi",
        "kırk dörder" to "kırk dörder",
        "elli altışar" to "elli altışar",
        "on beşerli gruplar" to "on beşerli gruplar",
        "yirmişer lira" to "yirmişer lira",
        "yirmi beşer bin lira" to "yirmi beşer bin lira",
        "beşer bin lira" to "beşer bin lira",
        "ikişer yüz lira" to "ikişer yüz lira",
        "beşer kişi ve on kişi" to "beşer kişi ve 10 kişi",
        "yirmi onarım" to "20 onarım",
        "yirmi beş eser" to "25 eser",
        "yirmi, beşer kişi" to "20, beşer kişi",
    )

    @Test fun digitsAlone() = run(
        "1800'lerden beri" to "1800'lerden beri",
        "yüzde 20'si" to "yüzde 20'si",
        "%10 indirim" to "%10 indirim",
        "saat 07:30" to "saat 07:30",
    )

    @Test fun idempotent() {
        for (s in listOf("bin dokuz yüz altmış yedide yüzde on", "saat dokuz otuz", "iki buçuk milyon", "yirmi birinci")) {
            val once = TurkishItn.apply(s)
            assertEquals(once, TurkishItn.apply(once), s)
        }
    }
}
