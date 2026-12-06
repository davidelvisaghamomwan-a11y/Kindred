package com.example.model

/**
 * Curated country and city suggestions used by profile location selection.
 * Users can still type a country or city that is not in this suggestion list.
 */
object LocationOptions {
    val COUNTRY_CITIES: LinkedHashMap<String, List<String>> = linkedMapOf(
        "United States" to listOf("San Francisco", "New York", "Los Angeles", "Chicago", "Austin", "Seattle", "Miami"),
        "United Kingdom" to listOf("London", "Manchester", "Edinburgh", "Bristol", "Birmingham", "Leeds"),
        "Canada" to listOf("Toronto", "Vancouver", "Montreal", "Calgary", "Ottawa", "Halifax"),
        "Nigeria" to listOf("Lagos", "Abuja", "Port Harcourt", "Ibadan", "Enugu", "Kano"),
        "France" to listOf("Paris", "Lyon", "Marseille", "Bordeaux", "Nice", "Toulouse"),
        "Germany" to listOf("Berlin", "Munich", "Hamburg", "Frankfurt", "Cologne", "Stuttgart"),
        "Spain" to listOf("Madrid", "Barcelona", "Valencia", "Seville", "Bilbao", "Malaga"),
        "Italy" to listOf("Rome", "Milan", "Florence", "Naples", "Turin", "Bologna"),
        "Netherlands" to listOf("Amsterdam", "Rotterdam", "Utrecht", "The Hague", "Eindhoven"),
        "Australia" to listOf("Sydney", "Melbourne", "Brisbane", "Perth", "Adelaide"),
        "Japan" to listOf("Tokyo", "Osaka", "Kyoto", "Yokohama", "Fukuoka", "Sapporo"),
        "South Korea" to listOf("Seoul", "Busan", "Incheon", "Daegu", "Jeju"),
        "India" to listOf("Mumbai", "Bengaluru", "New Delhi", "Hyderabad", "Pune", "Chennai"),
        "Brazil" to listOf("São Paulo", "Rio de Janeiro", "Belo Horizonte", "Curitiba", "Florianópolis"),
        "Kenya" to listOf("Nairobi", "Mombasa", "Kisumu", "Nakuru", "Eldoret"),
        "South Africa" to listOf("Cape Town", "Johannesburg", "Durban", "Pretoria", "Stellenbosch"),
        "Ghana" to listOf("Accra", "Kumasi", "Tamale", "Takoradi", "Cape Coast"),
        "United Arab Emirates" to listOf("Dubai", "Abu Dhabi", "Sharjah", "Ajman"),
        "Singapore" to listOf("Central Singapore", "Marina Bay", "Orchard", "Tampines", "Jurong"),
        "Mexico" to listOf("Mexico City", "Guadalajara", "Monterrey", "Playa del Carmen", "Oaxaca")
    )

    val COUNTRY_OPTIONS: List<String> = COUNTRY_CITIES.keys.toList()

    fun citiesForCountry(country: String): List<String> =
        COUNTRY_CITIES.entries
            .firstOrNull { it.key.equals(country.trim(), ignoreCase = true) }
            ?.value
            .orEmpty()
}
