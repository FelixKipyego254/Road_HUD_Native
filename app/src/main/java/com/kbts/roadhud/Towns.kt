package com.kbts.roadhud

import kotlin.math.*

// Offline fallback: nearest known town (approximate positions, Kenya focused).
object Towns {
    private val list = ("Nairobi,-1.286,36.817;Westlands,-1.268,36.811;Karen,-1.319,36.707;Kasarani,-1.220,36.897;Embakasi,-1.320,36.900;" +
        "Utawala,-1.289,36.974;Rongai,-1.396,36.744;Ngong,-1.364,36.655;Kikuyu,-1.246,36.663;Juja,-1.100,37.017;Syokimau,-1.360,36.940;" +
        "Kahawa,-1.183,36.933;Githurai,-1.190,36.920;Mombasa,-4.043,39.668;Kisumu,-0.092,34.768;Nakuru,-0.303,36.080;Eldoret,0.514,35.270;" +
        "Thika,-1.033,37.069;Naivasha,-0.717,36.431;Nanyuki,0.017,37.072;Nyeri,-0.420,36.948;Machakos,-1.518,37.263;Narok,-1.078,35.860;" +
        "Kisii,-0.682,34.767;Kakamega,0.283,34.752;Kitale,1.016,35.006;Malindi,-3.219,40.117;Garissa,-0.453,39.646;Meru,0.047,37.649;" +
        "Embu,-0.539,37.457;Kericho,-0.369,35.283;Isiolo,0.355,37.582;Lodwar,3.119,35.597;Voi,-3.396,38.556;Kitui,-1.367,38.011;" +
        "Nyahururu,0.040,36.362;Limuru,-1.106,36.643;Kiambu,-1.171,36.836;Ruiru,-1.146,36.961;Athi River,-1.452,36.979;Kitengela,-1.473,36.955;" +
        "Kajiado,-1.852,36.782;Namanga,-2.545,36.790;Mai Mahiu,-0.992,36.588;Gilgil,-0.497,36.320;Molo,-0.249,35.735;Naro Moru,-0.165,37.030;" +
        "Karatina,-0.483,37.127;Sagana,-0.667,37.203;Chuka,-0.333,37.650;Maua,0.231,37.940;Wote,-1.783,37.628;Sultan Hamud,-2.017,37.360;" +
        "Emali,-2.083,37.467;Makindu,-2.283,37.817;Kibwezi,-2.408,37.967;Mtito Andei,-2.690,38.167;Mariakani,-3.867,39.467;Kilifi,-3.630,39.850;" +
        "Lamu,-2.272,40.902;Diani,-4.283,39.567;Taveta,-3.400,37.683;Loitokitok,-2.917,37.517;Mwingi,-0.933,38.067;Marsabit,2.334,37.990;" +
        "Moyale,3.522,39.056;Wajir,1.747,40.057;Mandera,3.937,41.857;Bungoma,0.563,34.561;Busia,0.461,34.112;Homa Bay,-0.527,34.457;" +
        "Migori,-1.063,34.473;Bomet,-0.782,35.341;Sotik,-0.683,35.117;Kapsabet,0.203,35.100;Iten,0.670,35.508;Webuye,0.607,34.768;" +
        "Siaya,0.061,34.288;Kilgoris,-1.000,34.883;Rumuruti,0.267,36.533;Maralal,1.097,36.699;Ol Kalou,-0.270,36.380;Eldama Ravine,0.050,35.720;" +
        "Marigat,0.470,35.980;Kabarnet,0.492,35.743;Kapenguria,1.240,35.110;Mumias,0.337,34.488").split(';').map {
        val q = it.split(','); Triple(q[0], q[1].toDouble(), q[2].toDouble())
    }

    fun nearest(lat: Double, lon: Double): String {
        var best = ""; var bd = 40000.0
        for ((n, a, o) in list) {
            val dy = (a - lat) * 110540.0; val dx = (o - lon) * 111320.0 * cos(Math.toRadians(lat))
            val d = sqrt(dx * dx + dy * dy); if (d < bd) { bd = d; best = n }
        }
        return if (best.isEmpty()) "" else if (bd > 6000) "Near $best" else best
    }
}
