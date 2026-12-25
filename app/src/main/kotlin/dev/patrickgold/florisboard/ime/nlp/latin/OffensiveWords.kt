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
 * The English swear words, slurs and coarse words the keyboard treats with care. It never brings one up out of nothing,
 * and never takes one away from somebody who typed it: a listed one is a word like any other, and one the list leaves
 * out is left as typed ([LeftAsTyped]).
 *
 * Two questions, because the harm differs. A word in the strip can be ignored; a word Space wrote is in the message.
 *  - [neverOffered]: swear words, slurs and porn. Not as a completion, a swiped word or a next word, unless it is one
 *    of the user's own words. Typed in full it is known, so nothing changes it.
 *  - [neverWritten]: those, and words that are ordinary enough to complete (`ass`, `sex`, `rape`) but that no ordinary
 *    word may become: "wait a sec" must not turn into the other thing.
 *
 * Both give way where what was typed is no word at all but a slip of one of these. If it is a clear one (`fuvk`), the
 * word may be written like any other. If not (`shkt`), it depends on the kind: a swear word ([isSwearWord]) may stand
 * last in the strip, to be tapped, but for slurs and porn nothing changes. [OffensiveTypos] says when.
 *
 * The providers' `allowPossiblyOffensive` is always true and read by none, so nothing here depends on it.
 *
 * tools/glide-dict reads the sets out of this file (app_words.py), so that no generator puts one of these words into
 * the word list or on the right side of a misspelling. It takes the words between the triple quotes: keep them there,
 * in lower case, one form each. A form the shipped list holds and this file does not is a word like any other:
 * OffensiveWordsTest looks for those.
 */
internal object OffensiveWords {

    /**
     * Whether the English [word] is only ever offered to a user who made it one of their own words, or for a slip of
     * it: a clear one, or for a swear word one that is close.
     */
    fun neverOffered(word: String): Boolean = word.lowercase() in NEVER_OFFERED

    /** Whether no rule may write the English [word] in place of what was typed, but for a clear slip of it. */
    fun neverWritten(word: String): Boolean = word.lowercase() in ALL

    /**
     * Whether [word], in lower case, is one people swear with, and not ordinary enough to complete: of these words the
     * only ones the strip offers for a slip that is not clear.
     */
    fun isSwearWord(word: String): Boolean = word in SWEAR_WORDS

    /** Whether [word], in lower case, calls people something for what they are, or is used so more often than not. */
    fun isSlur(word: String): Boolean = word in SLURS || word in OFTEN_SLURS

    /** Words that call people something for what they are. */
    private val SLURS = words(
        """
        abo abos beaner beaners boong chink chinks chinky coolie coolies coon coons dago dagos darkie darkies dyke dykes
        fag faggot faggots fagot fagots fags gook gooks gyp gyppo gyppos honkies honky jap japs kaffir kaffirs kike
        kikes kraut krauts lesbo lesbos lezzie mong mongoloid mongs mulatto nigga niggas nigger niggers paki pakis poof
        poofs poofter poofters queers raghead ragheads retard retarded retards shemale shemales spastic spastics spaz
        spic spics squaw squaws tard tards towelhead towelheads trannies tranny wetback wetbacks wog wogs wop wops yid
        yids
        """,
    )

    /** Of [NEVER_WRITTEN]: history and other languages have them, too. */
    private val OFTEN_SLURS = setOf("homo", "homos", "negro", "negroes")

    /** What people swear with. */
    private val SWEAR_WORDS = words(
        """
        arsehole arseholes asshole assholes bastard bastards bat-shit batshit bitch bitch-ass bitched bitches bitching
        bitchy bollocks bullshit bullshitter bullshitting chicken-shit chickenshit clusterfuck cock cocks cocksucker
        cocksuckers cunt cunts dick dickhead dickheads dicks dipshit douchebag douchebags dumb-ass dumbass fuck fuck's
        fuck-all fuck-up fuck-ups fucked fucked-up fucken fucker fuckers fuckery fuckface fuckhead fuckin fucking fucks
        fucktard horseshit man-whore motherfucker motherfuckers motherfuckin motherfucking piece-of-shit pissed
        pissed-off pussies pussy pussy-whipped shit shit's shit-eating shit-faced shit-for-brains shit-hole shit-ton
        shite shitfaced shithead shitheads shithole shitless shitload shits shitter shittiest shitting shitty skank slag
        slags slut sluts slutty son-of-a-bitch tits titties titty twat twats un-fucking-believable wank wanked wanker
        wankers wanking whore whorehouse whorehouses whores whoring
        """,
    )

    /** Porn, and `rapist`. */
    private val PORN = words(
        """
        blowjob blowjobs bukkake creampie cumshot cumshots cunnilingus deepthroat dildo dildos fellatio gangbang
        gangbangs handjob handjobs jizz milf milfs nympho porn porno pornos pornstar pornstars rapist rapists rimjob
        upskirt
        """,
    )

    /** The words of [neverOffered], in lower case. */
    val NEVER_OFFERED = SWEAR_WORDS + PORN + SLURS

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

    /** All of them, in lower case. */
    val ALL = NEVER_OFFERED + NEVER_WRITTEN

    private fun words(text: String): Set<String> = text.split(' ', '\n').filterTo(HashSet()) { it.isNotEmpty() }
}
