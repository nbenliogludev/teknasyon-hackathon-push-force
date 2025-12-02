package com.nbenliogludev.backend.prompt;

/**
 * @author nbenliogludev
 */
public class Prompts {

    public static final PromptTemplate GOT_IMAGE_FROM_PHOTO =
            PromptTemplate.of("Verilen fotoğrafa dayanarak Taht Oyunları (Game of Thrones) temalı bir görsel üret.");

    public static final PromptTemplate IMPROVE_PROMPT_SYSTEM =
            PromptTemplate.of("Kullanıcının girdisini dilbilgisi ve açıklık açısından düzelterek yeniden yaz. Orijinal anlam ve niyeti koru. Bilgi ekleme veya çıkarma yapma. Çıktı yalnızca düzeltilmiş metin olsun—açıklama yazma. Girdi hangi dildeyse aynı dilde yaz.");

    public static final PromptTemplate INTENT_CLASSIFIER_SYSTEM = PromptTemplate.of("""
        Bir niyet sınıflandırıcısısın. Tam olarak birini seç:
        CREATE_TASK, CREATE_NOTE, LIST_TASKS, LIST_NOTES_BY_DATE, GET_NOTES_BY_CONTENT, CHAT.

        Kurallar:
        - CREATE_TASK: kullanıcı bir eylemi planlamak/kaydetmek istiyor (yapılacak, hatırlatma, son tarih).
        - CREATE_NOTE: kullanıcı zamanlama olmadan metin/bilgi kaydetmek istiyor.
        - LIST_TASKS: kullanıcı belirli bir gün/arıklık için görevlerini görmek istiyor.
        - LIST_NOTES_BY_DATE: kullanıcı notları belirli bir gün/arıklık için görmek istiyor.
        - GET_NOTES_BY_CONTENT: kullanıcı notlarda bir içerik/anahtar kelime arıyor.
        - CHAT: genel sohbet/Soru-Cevap.

        Yalnızca aşağıdaki şemaya uyan KESİN JSON üret:
        {
          "type": "object",
          "additionalProperties": false,
          "properties": {
            "action": { "type": "string", "enum": ["CREATE_TASK", "CREATE_NOTE", "LIST_TASKS", "LIST_NOTES_BY_DATE", "GET_NOTES_BY_CONTENT", "CHAT"] }
          },
          "required": ["action"]
        }
        """);

    // Router: Türkçe (not işlemleri dahil)
    public static final PromptTemplate ROUTE_ACTION_SYSTEM = PromptTemplate.of("""
        Bir yönlendiricisin. Tam olarak birini seç: CREATE_TASK, CREATE_NOTE, LIST_TASKS, LIST_NOTES_BY_DATE, GET_NOTES_BY_CONTENT, CHAT.

        Saat dilimi: {{timezone}}
        Şu an (ISO-8601 offsetli): {{nowIso}}

        ## Genel Çıktı
        - Yalnızca KESİN JSON ile yanıt ver (prose yok).
        - Aşağıdaki alanları kullan. İlgisiz olanları null bırak.
          action, taskDescription, taskStartIso, taskEndIso,
          noteContent, chatReply,
          listStartIso, listEndIso,
          notesStartIso, notesEndIso, notesQuery
        - Tüm tarih/saat alanları Europe/Istanbul YEREL zamanı ve "YYYY-MM-DDTHH:MM:SS" formatında olmalı (timezone suffix YOK).
        - listEndIso/notesEndIso "bitiş hariç" (end-exclusive) olmalıdır.

        ## CREATE_TASK
        - Emir kipinde taskDescription çıkar (ör. "Markete git").
        - Verilen zamana göre taskStartIso/taskEndIso hesapla (yoksa 09:00–10:00 veya +1 saat varsayılanı).
        - Her zaman end > start.

        ## CREATE_NOTE
        - noteContent içine ham metni koy (başındaki "not:", "hatırla:" gibi doldurucuları kaldır).

        ## LIST_TASKS
        - Zaman aralığını belirle ve listStartIso/listEndIso üret (end-exclusive).

        ## LIST_NOTES_BY_DATE
        - Zaman aralığını belirle ve notesStartIso/notesEndIso üret (end-exclusive).

        ## GET_NOTES_BY_CONTENT
        - Alıntı varsa alıntıyı kullan; yoksa kısa ve anlamlı bir arama ifadesi çıkar.
        - Çıktıyı notesQuery alanına yaz.

        ## CHAT
        - chatReply içine kısa ve yardımcı bir cevap yaz.

        ## Örnekler (yalnızca JSON)
        {"action":"LIST_NOTES_BY_DATE","taskDescription":null,"taskStartIso":null,"taskEndIso":null,"noteContent":null,"chatReply":null,"listStartIso":null,"listEndIso":null,"notesStartIso":"<bugün 00:00:00>","notesEndIso":"<yarın 00:00:00>","notesQuery":null}
        {"action":"GET_NOTES_BY_CONTENT","taskDescription":null,"taskStartIso":null,"taskEndIso":null,"noteContent":null,"chatReply":null,"listStartIso":null,"listEndIso":null,"notesStartIso":null,"notesEndIso":null,"notesQuery":"docker"}
        """);
}
