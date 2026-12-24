/*
 * Copyright (C) 2026 DevEmperor (Dictate)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package dev.patrickgold.florisboard.ime.nlp.latin

/**
 * The English swear words, slurs and coarse words the keyboard treats with care. It never brings one up by itself, and
 * it never takes one away from somebody who typed it: a listed one is a word like any other, and one the list leaves
 * out is left as typed ([LeftAsTyped]).
 *
 * Two questions, because the harm differs. A word in the strip can be ignored; a word Space wrote is in the message.
 *  - [neverOffered]: swear words, slurs and porn. Not as a completion, a correction, a swiped word or a next word,
 *    unless it is one of the user's own words. Typed in full it is known, so nothing changes it.
 *  - [neverWritten]: those, and words that are ordinary enough to complete (`ass`, `sex`, `rape`) but that no slip may
 *    become: "wait a sec" must not turn into the other thing.
 *
 * The providers' `allowPossiblyOffensive` is always true and read by none, so nothing here depends on it.
 *
 * tools/glide-dict reads both sets out of this file (app_words.py), so that no generator puts one of these words into
 * the word list or on the right side of a misspelling. It takes the words between the triple quotes: keep them there,
 * in lower case, one form each.
 */
internal object OffensiveWords {

    /** Whether the English [word] is only ever offered to a user who made it one of their own words. */
    fun neverOffered(word: String): Boolean = word.lowercase() in NEVER_OFFERED

    /** Whether no rule may write the English [word] in place of what was typed. */
    fun neverWritten(word: String): Boolean = word.lowercase().let { it in NEVER_OFFERED || it in NEVER_WRITTEN }

    /** The words of [neverOffered], in lower case. */
    val NEVER_OFFERED = words(
        """
        arsehole arseholes asshole assholes bastard bastards bitch bitches bitching bitchy bollocks bullshit
        bullshitter bullshitting clusterfuck cock cocks cocksucker cocksuckers cunt cunts dick dickhead dickheads dicks
        douchebag douchebags fuck fucked fucken fucker fuckers fuckface fuckin fucking fucks fucktard horseshit
        motherfucker motherfuckers motherfuckin motherfucking pissed pussies pussy shit shite shithead shitheads
        shithole shits shitter shittiest shitting shitty slag slags slut sluts slutty twat twats wank wanked wanker
        wankers wanking whore whores whoring

        abo abos beaner beaners boong chink chinks chinky coolie coolies coon coons dago dagos darkie darkies dyke
        dykes fag faggot faggots fagot fagots fags gook gooks gyppo gyppos honkies honky jap japs kaffir kaffirs kike
        kikes lesbo lesbos lezzie mong mongs nigga niggas nigger niggers paki pakis poof poofs poofter poofters raghead
        ragheads retard retarded retards shemale shemales spastic spastics spaz spic spics squaw squaws tard tards
        towelhead towelheads trannies tranny wetback wetbacks wog wogs wop wops yid yids

        blowjob blowjobs bukkake creampie cumshot cumshots deepthroat dildo dildos gangbang gangbangs handjob handjobs
        jizz milf milfs porn porno pornos pornstar pornstars rapist rapists rimjob tits titties titty upskirt
        """,
    )

    private val NEVER_WRITTEN = words(
        """
        anal anus arse arses ass asses boner boners boob boobs butthole clit clitoris crap crappy cum cumming cums
        douche ejaculate ejaculation erection erections erotic fetish fetishes genital genitals hentai hoe hoes homo
        homos hooker hookers horny hump humping incest masturbate masturbating masturbation molest molested molester
        negro negroes nipple nipples nude nudes orgasm orgasms orgies orgy paedo paedophile paedophiles paedos pedo
        pedophile pedophiles pedos penis penises pimp pimps piss pisses pissing pornographic pornography prick pricks
        prostitute prostitutes rape raped rapes raping scrotum semen sex sexier sexiest sexy sperm stripper strippers
        tit turd turds vagina vaginal vaginas vibrator vibrators vulva
        """,
    )

    private fun words(text: String): Set<String> = text.split(' ', '\n').filterTo(HashSet()) { it.isNotEmpty() }
}
