package com.museai.container

import java.time.Instant
import java.time.ZoneId

/**
 * Profil region per akun: dipakai untuk menyamakan timezone, locale, dan Accept-Language
 * WebView dengan region exit IP yang benar-benar terukur dari dalam halaman.
 */
object MuseRegion {

    data class Profile(val timeZone: String, val locale: String, val acceptLanguage: String)

    /** region berdasarkan kode negara ISO-3166 alpha-2 hasil api.country.is. */
    fun profileFor(country: String): Profile? = when (country.uppercase()) {
        "US" -> Profile("America/New_York", "en-US", "en-US,en;q=0.9")
        "SG" -> Profile("Asia/Singapore", "en-SG", "en-SG,en;q=0.9")
        "GB", "UK" -> Profile("Europe/London", "en-GB", "en-GB,en;q=0.9")
        "DE" -> Profile("Europe/Berlin", "de-DE", "de-DE,de;q=0.9,en;q=0.8")
        "JP" -> Profile("Asia/Tokyo", "ja-JP", "ja-JP,ja;q=0.9,en;q=0.8")
        "ID" -> Profile("Asia/Jakarta", "id-ID", "id-ID,id;q=0.9,en;q=0.8")
        "NL" -> Profile("Europe/Amsterdam", "nl-NL", "nl-NL,nl;q=0.9,en;q=0.8")
        "FR" -> Profile("Europe/Paris", "fr-FR", "fr-FR,fr;q=0.9,en;q=0.8")
        else -> null
    }

    /** Offset getTimezoneOffset() JS (menit untuk ditambahkan ke local agar jadi UTC). */
    fun jsTimezoneOffsetMinutes(timeZone: String): Int = runCatching {
        -(ZoneId.of(timeZone).rules.getOffset(Instant.now()).totalSeconds / 60)
    }.getOrDefault(0)

    /**
     * Skrip document-start yang menimpa timezone, locale, navigator.language, dan
     * Intl.DateTimeFormat agar terlihat seperti berada di region target.
     */
    fun documentStartScript(profile: Profile): String {
        val off = jsTimezoneOffsetMinutes(profile.timeZone)
        return """
            (function(){
              try{
                var TZ=${'"'}${profile.timeZone}${'"'}, OFF=$off, LANG=${'"'}${profile.locale}${'"'};
                try{ Object.defineProperty(navigator,'language',{get:function(){return LANG;},configurable:true}); }catch(e){}
                try{ Object.defineProperty(navigator,'languages',{get:function(){return [LANG];},configurable:true}); }catch(e){}
                try{
                  var ro=Intl.DateTimeFormat.prototype.resolvedOptions;
                  Intl.DateTimeFormat.prototype.resolvedOptions=function(){
                    var o=ro.call(this); try{ o.timeZone=TZ; o.locale=LANG; }catch(e){} return o;
                  };
                }catch(e){}
                try{ Date.prototype.getTimezoneOffset=function(){return OFF;}; }catch(e){}
                try{
                  var _origDateToString = Date.prototype.toString;
                  Date.prototype.toString=function(){
                    try{
                      return this.toLocaleString('en-US',{weekday:'short',year:'numeric',month:'short',day:'2-digit',hour:'2-digit',minute:'2-digit',second:'2-digit',timeZone:TZ,timeZoneName:'short'});
                    }catch(e){ return _origDateToString.call(this); }
                  };
                }catch(e){}
              }catch(e){}
            })();
        """.trimIndent()
    }
}
