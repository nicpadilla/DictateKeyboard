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
 * English names of two words, some of three, of which at least one is an ordinary word as well. The word list gives a
 * name its capital by itself, and of these it wrote half: "new York", "Google maps", "south Africa", "Elon musk".
 *
 * Only what is hardly ever anything else in small letters: no "good friday", "best buy" or "doctor who". Nor what
 * is a common noun as well, as "app store" and "supreme court" are, and no name that has an `of` in it.
 */
internal object NamesOfTwoWords {
    /** The first word of each and what follows it. */
    private const val NAMES = """
        Air: Canada, France, India | Alfa: Romeo | Amazon: Prime | American: Airlines, Express | Anfield: Road |
        Angry: Birds | Anzac: Day | Apple: Maps, Music, Pay, Store, TV, Watch | Arctic: Monkeys | Ariana: Grande |
        Ash: Wednesday | Aston: Villa | Atlanta: Falcons, Hawks | Atlantic: City, Ocean | Australia: Day | Backstreet:
        Boys | Baltimore: Ravens | Bay: Area | Beach: Boys | Bear: Grylls | Bermuda: Triangle | Bethnal: Green | Big:
        Ben | Bill: Clinton, Gates | Birmingham: City | Black: Friday, Sabbath, Sea | Blackburn: Rovers | Bolton:
        Wanderers | Bon: Jovi | Bondi: Beach | Bonfire: Night | Boxing: Day | Bristol: City, Rovers | British: Airways
        | Britney: Spears | Brooklyn: Bridge, Nets | Buckingham: Palace | Buffalo: Bills | Bugs: Bunny | Burger: King
        | Canada: Day | Canary: Islands, Wharf | Candy: Crush | Cape: Cod, Town, Verde | Capitol: Hill | Captain:
        America | Cardiff: City | Caspian: Sea | Cayman: Islands | Central: America, Park | Champions: League |
        Charing: Cross | Charlie: Brown | Charlton: Athletic | Chicago: Bears, Bulls, Cubs | Chris: Brown | Christmas:
        Day, Eve | Cleveland: Browns | Coca: Cola | Colorado: Springs | Coney: Island | Cook: Islands | Covent: Garden
        | Crystal: Palace | Cyber: Monday | Daft: Punk | Daily: Mail | Dairy: Queen | Dallas: Cowboys, Mavericks |
        Dead: Sea | Death: Valley | Declan: Rice | Delta: Airlines | Denver: Nuggets | Depeche: Mode | Derby: County |
        Des: Moines | Detroit: Lions, Pistons, Tigers | Deutsche: Bank | Diet: Coke | Disney: Channel, Plus, World |
        Dolly: Parton | Donald: Duck | Downing: Street | Dr: Pepper | Dunkin: Donuts | East: Africa, Anglia, Asia,
        Asian, Midlands, Sussex, Yorkshire | Easter: Island | Ed: Sheeran | Eiffel: Tower | El: Salvador | Ellis:
        Island | Elon: Musk | Emma: Stone | Europa: League | European: Union | Facebook: Marketplace, Messenger |
        Falkland: Islands | Father: Christmas | Father's: Day | Fathers: Day | Fleetwood: Mac | Foo: Fighters | Ford:
        Fiesta, Focus | Formula: One | Fort: Lauderdale, Myers, Worth | Fox: News | General: Electric, Motors |
        George: Bush | Gold: Coast | Golden: Gate, Globes, State | Golders: Green | Google: Assistant, Calendar,
        Chrome, Classroom, Cloud, Docs, Drive, Earth, Maps, Meet, Pay, Photos, Play, Sheets, Translate | Gordon: Brown
        | Grand: Canyon, Central, Prix, Rapids | Great: Britain | Green: Bay | Harry: Styles | Hemel: Hempstead |
        High: Wycombe | Holiday: Inn | Holy: Bible, Spirit | Home: Depot | Houston: Rockets | Hull: City | Huntington:
        Beach | Hyde: Park | Imagine: Dragons | Independence: Day | Indian: Ocean | Inter: Milan | Iron: Maiden, Man |
        Ivory: Coast | Jack: Black, Daniels, White | James: Bond, Brown | Jersey: City | Jimmy: Page | Joe: Root |
        Johnnie: Walker | Johnny: Cash | Kansas: City | Kanye: West | Kate: Bush | King: Charles, James | King's:
        Cross | Kings: Cross | Labor: Day | Lake: Como, District, Erie, Garda, Michigan, Placid, Superior, Tahoe |
        Land: Rover | Las: Cruces, Palmas, Vegas | Leamington: Spa | Led: Zeppelin | Leeds: United | Leicester: City |
        Linkin: Park | Loch: Lomond, Ness | London: Bridge | Long: Island | Los: Alamos, Angeles, Gatos | Love: Island |
        Man: City, United, Utd | Manchester: City, United |
        Mario: Kart | Mark: Zuckerberg | Maundy: Thursday | Mediterranean: Sea | Memorial: Day | Mexico: City | Miami:
        Beach, Dolphins, Heat | Mickey: Mouse | Microsoft: Edge, Office, Teams, Word | Middle: East, Eastern | Mike:
        Pence | Milwaukee: Bucks | Minnie: Mouse | Mother's: Day | Mothers: Day | Mount: Everest, Rushmore | Mountain:
        Dew | Myrtle: Beach | Napa: Valley | New: Brunswick, Caledonia, Delhi, England, Guinea, Hampshire, Jersey,
        Mexico, Orleans, York, York City, York Times, Yorker, Yorkers, Zealand, Zealander, Zealanders | Newcastle:
        United | Niagara: Falls | North: Africa, America, American, Carolina, Dakota, Korea, Korean, Macedonia, Sea,
        Wales, Yorkshire | Northern: Ireland | Norwich: City | Notre: Dame | Notting: Hill | Nottingham: Forest |
        Notts: County | Oakland: Raiders | Oklahoma: City | Old: Navy, Trafford | Olympic: Games | Orlando: Magic |
        Oxford: Circus, Street | Pacific: Ocean | Palm: Beach, Springs, Sunday | Panama: Canal, City | Peak: District
        | Peaky: Blinders | Pearl: Jam | Peppa: Pig | Philadelphia: Eagles | Phoenix: Suns | Piers: Morgan | Pink:
        Floyd | Pizza: Express, Hut | Pope: Francis, Leo | Post: Malone | Premier: Inn, League | Prime: Video |
        Prince: Andrew, Charles, George, Harry, William | Princess: Anne, Charlotte, Diana | Quebec: City | Queen:
        Camilla, Elizabeth, Victoria | Range: Rover | Real: Madrid | Red: Bull, Sox | Remembrance: Day, Sunday |
        Rhode: Island | Robin: Hood, Williams | Rolling: Stones | Rolls: Royce | Royal: Mail, Navy | Ryan: Gosling |
        Sacramento: Kings | Salt: Lake, Lake City | Samsung: Galaxy, Pay | Scotland: Yard | Sharon: Stone | Sheffield:
        United | Shepherd's: Bush | Shepherds: Bush | Silicon: Valley | Sky: News, Sports | Snoop: Dogg | South:
        Africa, African, Africans, America, American, Asia, Asian, Australia, Carolina, Dakota, Korea, Korean, Park,
        Sudan, Wales, Yorkshire | Southeast: Asia, Asian | Spice: Girls | St: Albans, Andrews, George, Helena, Helens,
        Ives, John, Kitts, Louis, Lucia, Mary's, Pancras, Patrick, Patrick's, Paul, Petersburg | Stamford: Bridge |
        Stanley: Cup | Star: Trek, Wars | Staten: Island | Stephen: Fry, King | Steve: Jobs | Stockport: County |
        Stoke: City | Suez: Canal | Sunshine: Coast | Super: Bowl, Mario | Swansea: City | Taco: Bell | Tampa: Bay |
        Taylor: Swift | Thanksgiving: Day | Tiger: Woods | Times: Square | Tom: Cruise, Hardy | Toronto: Raptors |
        Tower: Bridge, Hamlets | Trader: Joe's, Joes | Tunbridge: Wells | Uncle: Sam | United: Airlines, Arab,
        Kingdom, Nations, States | Usain: Bolt | Utah: Jazz | Valentine's: Day | Valentines: Day | Vatican: City |
        Venice: Beach | Veterans: Day | Victoria's: Secret | Victorias: Secret | Virgin: Atlantic, Islands, Media |
        Virginia: Beach | Wall: Street, Street Journal | Washington: Post | Wells: Fargo | West: Africa, Bromwich,
        Ham, Indies, Midlands, Sussex, Virginia, Yorkshire | Western: Australia, Union | White: Sox | Wigan: Athletic
        | Will: Ferrell, Smith | Wonder: Woman | World: Cup, Series
    """

    /** Names the word list has that are ordinary words right after these: "aloe vera", "pro bono", "my nick", "18 wheeler". */
    private val WORDS_AFTER: Map<String, Set<String>> = mapOf(
        "bono" to setOf("pro"),
        "gallo" to setOf("de"),
        "hoover" to setOf("a", "my", "the", "to"),
        "mick" to setOf("the"),
        "nick" to setOf(
            "a", "change", "cool", "her", "his", "my", "new", "nice", "old", "real", "same", "the", "their", "this", "your",
        ),
        "vera" to setOf("aloe"),
        "verde" to setOf("salsa"),
        "wheeler" to setOf("18", "2", "3", "4", "6", "eighteen", "four", "open", "six", "three", "two"),
    )

    /** The words up to the last one of a name that are no name there: a shirt, or a turtle that lives no more. */
    private val NO_NAME = Regex(
        """(?:.* )?(?:(?:(?:my|your|his|her|our|their)|(?:get|got|getting|buy|bought|buying|need|want|wear|wearing|wore|""" +
            """order|ordered) an?)(?: \S+)? new jersey|an? (?:dead sea|green bay|salt lake))""",
    )

    /**
     * Whether [word], folded, is no name after the text [before] it although the word list writes it as one: the plant's
     * in "aloe vera" where "Vera" is somebody. People write those small as often as with a capital, or far more often.
     */
    fun isWordAfter(before: CharSequence, word: String): Boolean {
        val words = WORDS_AFTER[word.removeSuffix("s")] ?: return false
        return before.trimEnd(' ', '-').takeLastWhile { !it.isWhitespace() && it != '-' }.toString().lowercase() in words
    }

    /** Each name by its words in small letters. */
    private val byWords: Map<String, String> = NAMES.split('|').flatMap { entry ->
        val (first, others) = entry.split(':')
        others.split(',').map { "${first.trim()} ${it.trim()}" }
    }.associateBy { it.lowercase() }

    /** How many words before one [lastWord] and [firstWord] look at. */
    const val WORDS_BEFORE = 5

    /** What they end with. Hardly a word asked about does, and most of them are asked about at every key. */
    private val lastWords: Set<String> = byWords.keys.mapTo(HashSet()) { it.substringAfterLast(' ') }

    /**
     * How [word], folded, is written where it ends one of the names after [before], the words before it, or null: `York`
     * after "new", and `City` after "new york". Its possessive too. Not `Jersey` in "wearing my new jersey".
     */
    fun lastWord(before: List<String>, word: String): String? {
        val (name, ending) = named(before, word)?.let { it to "" }
            ?: named(before, word.removeSuffix("'s"))?.let { it to "'s" } ?: return null
        return name.substringAfterLast(' ') + ending
    }

    /**
     * How [word], folded, is written where it begins one of the names with [next], the word right after it. [before] are
     * the words before it, which may say that it is none ([NO_NAME]).
     */
    fun firstWord(word: String, next: String, before: List<String> = emptyList()): String? =
        (named(before + word, next, 1) ?: named(before + word, next.removeSuffix("'s"), 1))?.substringBefore(' ')

    /** The name that [word] ends after at most [most] of the words [before] it. */
    private fun named(before: List<String>, word: String, most: Int = 2): String? {
        if (word !in lastWords) return null
        val name = (minOf(most, before.size) downTo 1).firstNotNullOfOrNull { count ->
            byWords[(before.takeLast(count) + word).joinToString(" ")]
        }
        return name?.takeUnless { NO_NAME.matches((before + word).joinToString(" ")) }
    }
}
