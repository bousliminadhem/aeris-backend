"""Clinical content for the Aeris demo history seed.

Everything here is hand-written synthetic text: chief complaints, clinician notes,
patient-facing visit explainers, prescriptions and message threads. None of it is
model output. Placeholders such as {spo2} are filled from the vitals the generator
records for the same encounter, so notes and summaries agree with the chart.
"""

# --------------------------------------------------------------------------- staff

SPECIALTIES_NEW = ["Cardiology", "Internal medicine", "Paediatrics"]

# key -> (email, display name, specialty, title, languages, clinic, city, lat, lon, bio, licence)
NEW_DOCTORS = {
    "benammar": ("benammar@aeris.test", "Dr. Youssef Ben Ammar", "Cardiology", "Cardiologist",
                 "Arabic, French, English", "Aeris Clinic", "Tunis", 36.806500, 10.181500,
                 "Chest pain assessment, blood pressure and cholesterol management, and heart rhythm follow-up.", "TN-CNOM-21874"),
    "mejri": ("mejri@aeris.test", "Dr. Mehdi Mejri", "Cardiology", "Cardiologist",
                "Arabic, French, English", "Aeris Sfax Centre", "Sfax", 34.740600, 10.760300,
                "Heart failure clinic and long-term cardiac follow-up, with a focus on clear treatment plans.", "TN-CNOM-23310"),
    "trabelsi": ("trabelsi@aeris.test", "Dr. Leila Trabelsi", "Pulmonology", "Pulmonologist",
                 "Arabic, French, English", "North Health Centre", "Ariana", 36.862500, 10.195600,
                 "Asthma, COPD, sleep-disordered breathing and interstitial lung disease.", "TN-CNOM-19452"),
    "jaziri": ("jaziri@aeris.test", "Dr. Karim Jaziri", "Emergency medicine", "Emergency physician",
               "Arabic, French", "Aeris Clinic", "Tunis", 36.806500, 10.181500,
               "Same-day assessment of breathing problems, chest pain and acute infections.", "TN-CNOM-24467"),
    "chaabane": ("chaabane@aeris.test", "Dr. Sarra Chaabane", "Internal medicine", "Internist",
                  "Arabic, French, English", "Aeris Sousse Centre", "Sousse", 35.825600, 10.608400,
                  "Complex chronic conditions: diabetes, hypertension and cardiometabolic risk.", "TN-CNOM-22051"),
    "gharbi": ("gharbi@aeris.test", "Dr. Hana Gharbi", "Paediatrics", "Paediatrician",
               "Arabic, French, English", "Riverside Practice", "La Marsa", 36.878300, 10.324700,
               "Children's breathing problems: wheeze, asthma, bronchiolitis and croup.", "TN-CNOM-20938"),
    "khelifi": ("khelifi@aeris.test", "Dr. Amine Khelifi", "Primary care", "General practitioner",
               "Arabic, French", "Aeris Monastir Practice", "Monastir", 35.764300, 10.811300,
               "Family medicine with a special interest in respiratory health and prevention.", "TN-CNOM-25102"),
}

# Existing doctors whose missing onboarding fields we complete (only NULL fields are filled).
EXISTING_DOCTOR_FILL = {
    4: ("Pulmonologist", "TN-CNOM-17320"),
    5: ("General practitioner", "TN-CNOM-18011"),
}

# key -> (email, display name, active)
NEW_NURSES = {
    "mansouri": ("i.mansouri@aeris.test", "Ines Mansouri", True),
    "zouari": ("h.zouari@aeris.test", "Hamza Zouari", True),
    "belhadj": ("r.belhadj@aeris.test", "Rania Belhadj", True),
    "ferchichi": ("s.ferchichi@aeris.test", "Skander Ferchichi", True),
    "cherif": ("a.cherif@aeris.test", "Amel Cherif", False),  # locum, account disabled when the contract ended
}
NEW_ADMINS = {"kchaou": ("s.kchaou@aeris.test", "Salma Kchaou")}

# Weekly clinic templates (local Africa/Tunis time): (weekday 1=Mon, start "HH:MM", end "HH:MM")
CLINIC_RULES = {
    "park": [(1, "08:30", "12:30"), (3, "14:00", "17:00"), (4, "08:30", "12:30")],
    "moreau": [(1, "14:00", "17:30"), (2, "08:30", "12:30"), (4, "14:00", "17:30")],
    "haddad": [(1, "08:30", "12:00"), (3, "08:30", "12:00"), (5, "08:30", "12:00")],
    "benammar": [(1, "09:00", "12:30"), (2, "14:00", "17:00"), (4, "09:00", "12:30")],
    "mejri": [(2, "09:00", "12:30"), (3, "14:00", "17:00"), (5, "09:00", "12:00")],
    "trabelsi": [(2, "14:00", "17:30"), (3, "08:30", "12:30"), (5, "14:00", "17:00")],
    "jaziri": [(2, "08:30", "11:30"), (4, "14:00", "17:00")],
    "chaabane": [(1, "14:00", "17:30"), (3, "09:00", "12:30"), (5, "09:00", "12:30")],
    "gharbi": [(1, "09:00", "12:30"), (2, "14:00", "17:00"), (4, "09:00", "12:30"), (5, "14:00", "16:30")],
    "khelifi": [(2, "08:30", "12:30"), (3, "14:00", "17:30"), (5, "08:30", "12:30")],
}

UNAVAILABILITY_FUTURE = [
    # (doctor key, start day offset, days, reason)
    ("moreau", 11, 2, "European Respiratory Society regional meeting"),
    ("benammar", 23, 4, "Annual leave"),
    ("gharbi", 16, 1, "Hospital teaching day"),
]

RATINGS = {
    "benammar": (4.8, 41, ["Took my chest pain seriously and explained each test.",
                           "Clear plan for my blood pressure, and he answered every question.",
                           "Very thorough; the follow-up call came exactly when promised."]),
    "mejri": (4.7, 28, ["Patient and calm; my father finally understands his heart medicines.",
                          "Helpful heart failure clinic, the weight diary advice made a difference.",
                          "Appointments sometimes run late but he never rushes you."]),
    "trabelsi": (4.9, 37, ["Changed my inhaler and I sleep through the night again.",
                           "Explained my lung function results in plain words.",
                           "Kind and precise. The CPAP follow-up was well organised."]),
    "jaziri": (4.6, 22, ["Seen quickly when I could not breathe properly. Reassuring.",
                         "Efficient and clear about when to come back."]),
    "chaabane": (4.7, 31, ["Looks at the whole picture, not just one number.",
                            "Good at simplifying a long list of tablets.",
                            "Friendly, and the clinic messages get answered within a day."]),
    "gharbi": (4.9, 46, ["Wonderful with my daughter during her wheezy episode.",
                         "Showed us how to use the spacer properly. No more panic at night.",
                         "Calm, warm and very clear with parents."]),
    "khelifi": (4.6, 19, ["Good listener, follows up on time.",
                         "Sorted out my long-standing cough step by step."]),
}

GUIDELINES = [
    ("Global Strategy for Asthma Management and Prevention", "Global Initiative for Asthma (GINA)", 2024, "2024 update",
     "https://ginasthma.org/reports/", "Publisher terms; full text not yet licensed for import"),
    ("Global Strategy for Prevention, Diagnosis and Management of COPD", "Global Initiative for Chronic Obstructive Lung Disease (GOLD)", 2024, "2024 report",
     "https://goldcopd.org/2024-gold-report/", "Publisher terms; full text not yet licensed for import"),
    ("ESC Guidelines for the management of arterial hypertension", "European Society of Cardiology / ESH", 2023, "2023",
     "https://www.escardio.org/Guidelines", "Publisher terms; awaiting permission"),
    ("ESC Guidelines for the diagnosis and treatment of acute and chronic heart failure", "European Society of Cardiology", 2023, "2023 focused update",
     "https://www.escardio.org/Guidelines", "Publisher terms; awaiting permission"),
    ("Community-acquired pneumonia in adults: diagnosis and management", "NICE", 2023, "NG138 (updated)",
     "https://www.nice.org.uk/guidance/ng138", "NICE UK Open Content Licence (check before import)"),
    ("Chronic cough in adults and adolescents", "European Respiratory Society", 2020, "ERS guideline",
     "https://erj.ersjournals.com/", "Publisher terms; full text not yet licensed for import"),
]

# --------------------------------------------------------------------------- patient names

NAMES = {
    "tn": {
        "F": ["Amira", "Salma", "Ines", "Yasmine", "Mariem", "Nour", "Sarra", "Hela", "Asma", "Fatma", "Rim", "Olfa",
              "Sonia", "Khadija", "Emna", "Wafa", "Najet", "Mouna", "Imen", "Dorra", "Houda", "Zeineb", "Aicha", "Samia",
              "Rania", "Chaima", "Malek", "Syrine", "Nesrine", "Hajer", "Latifa", "Jamila", "Saida", "Arij", "Eya", "Lina"],
        "M": ["Mohamed", "Ahmed", "Youssef", "Ali", "Hamza", "Skander", "Aziz", "Walid", "Bilel", "Mehdi", "Anis", "Slim",
              "Nabil", "Hichem", "Habib", "Moncef", "Rached", "Fethi", "Tarek", "Mourad", "Lotfi", "Adel", "Wassim", "Ghassen",
              "Amine", "Omar", "Firas", "Karim", "Sami", "Khaled", "Ridha", "Mokhtar", "Nizar", "Yassine", "Iheb", "Rayen"],
        "last": ["Ben Ali", "Ben Salem", "Jebali", "Hammami", "Chebbi", "Ayari", "Riahi", "Gharsallah", "Dridi", "Sassi",
                 "Bouazizi", "Mabrouk", "Ben Youssef", "Jlassi", "Kammoun", "Baccouche", "Mzoughi", "Saidi", "Ellouze",
                 "Guesmi", "Hamdi", "Karoui", "Belhaj", "Tlili", "Masmoudi", "Ouertani", "Bouzid", "Ben Hassine", "Fourati",
                 "Abidi", "Ben Romdhane", "Hajji", "Laabidi", "Najjar", "Turki", "Zghal", "Bouslama", "Mrad", "Sellami", "Khemiri"],
        "langs": ["ar", "fr", "fr", "ar", "en"],
        "phone": "tn",
    },
}
ORIGIN_WEIGHTS = [("tn", 1.0)]
CITIES = ["Tunis", "Tunis", "Tunis", "Ariana", "La Marsa", "Carthage", "Le Bardo", "Ben Arous", "La Goulette",
          "Manouba", "Hammamet", "Nabeul", "Sousse", "Sousse", "Sfax", "Sfax", "Monastir", "Bizerte", "Ariana", "La Marsa"]
CONTACT_RELATION = ["spouse", "daughter", "son", "sister", "brother", "mother", "father", "partner", "friend"]

# --------------------------------------------------------------------------- vitals profiles

# severity -> ranges (low, high); BP comes from the patient's baseline unless overridden.
SEVERITY = {
    "stable":   {"SPO2": (95, 99), "HEART_RATE": (62, 86), "RESP_RATE": (12, 18), "TEMPERATURE": (36.4, 37.1)},
    "mild":     {"SPO2": (94, 97), "HEART_RATE": (78, 96), "RESP_RATE": (17, 22), "TEMPERATURE": (36.6, 37.4)},
    "moderate": {"SPO2": (91, 94), "HEART_RATE": (94, 112), "RESP_RATE": (21, 26), "TEMPERATURE": (36.8, 37.7)},
    "severe":   {"SPO2": (86, 90), "HEART_RATE": (104, 124), "RESP_RATE": (25, 32), "TEMPERATURE": (36.9, 38.0)},
    "febrile":  {"SPO2": (90, 94), "HEART_RATE": (100, 121), "RESP_RATE": (22, 28), "TEMPERATURE": (38.5, 39.6)},
    "cardiac":  {"SPO2": (95, 98), "HEART_RATE": (68, 98), "RESP_RATE": (14, 19), "TEMPERATURE": (36.4, 37.0)},
    "hf_decomp": {"SPO2": (90, 94), "HEART_RATE": (88, 108), "RESP_RATE": (20, 26), "TEMPERATURE": (36.4, 37.0)},
    "af_fast":  {"SPO2": (94, 98), "HEART_RATE": (118, 146), "RESP_RATE": (16, 22), "TEMPERATURE": (36.4, 37.0)},
    "child_wheeze": {"SPO2": (91, 95), "HEART_RATE": (118, 150), "RESP_RATE": (30, 44), "TEMPERATURE": (36.8, 38.2)},
    "child_stable": {"SPO2": (97, 99), "HEART_RATE": (84, 112), "RESP_RATE": (18, 26), "TEMPERATURE": (36.4, 37.2)},
}

# --------------------------------------------------------------------------- prescriptions

RX = {
    "salbutamol": ("Salbutamol 100 mcg inhaler", "2 puffs", "Inhaled (spacer)", "When needed, up to 4 times a day", "Ongoing",
                   "Use for breathlessness or wheeze. If you need it more than every 4 hours, contact the clinic."),
    "budform": ("Budesonide/formoterol 200/6 inhaler", "1 inhalation", "Inhaled", "Twice daily", "3 months, then review",
                "Rinse your mouth after each use."),
    "budform_mart": ("Budesonide/formoterol 200/6 inhaler (maintenance and reliever)", "1 inhalation", "Inhaled",
                     "Twice daily plus 1 extra inhalation when needed (max 8 a day)", "3 months, then review",
                     "Rinse your mouth after use. Contact us if you need more than 8 inhalations in a day."),
    "flutsalm": ("Fluticasone/salmeterol 250/50 inhaler", "1 inhalation", "Inhaled", "Twice daily", "3 months, then review",
                 "Rinse your mouth after each use."),
    "montelukast": ("Montelukast 10 mg tablet", "10 mg", "Oral", "Once daily in the evening", "3 months",
                    "Tell us about any change in mood or sleep."),
    "pred40": ("Prednisolone 5 mg tablets", "40 mg (8 tablets)", "Oral", "Once daily with breakfast", "5 days",
               "Take with food. No need to taper after 5 days."),
    "pred30": ("Prednisolone 5 mg tablets", "30 mg (6 tablets)", "Oral", "Once daily with breakfast", "5 days",
               "Take with food. No need to taper after 5 days."),
    "tiotropium": ("Tiotropium 2.5 mcg Respimat", "2 puffs", "Inhaled", "Once daily", "Ongoing", "Same time each day."),
    "umecvil": ("Umeclidinium/vilanterol 55/22 inhaler", "1 inhalation", "Inhaled", "Once daily", "Ongoing", "Same time each day."),
    "triple": ("Fluticasone furoate/umeclidinium/vilanterol 92/55/22 inhaler", "1 inhalation", "Inhaled", "Once daily", "Ongoing",
               "Rinse your mouth after use."),
    "coamox": ("Amoxicillin/clavulanic acid 1 g tablet", "1 g", "Oral", "Twice daily", "7 days", "Finish the course even if you feel better."),
    "doxy": ("Doxycycline 100 mg capsule", "200 mg on day 1, then 100 mg", "Oral", "Once daily", "5 days",
             "Take upright with a full glass of water; avoid strong sun."),
    "clari": ("Clarithromycin 500 mg tablet", "500 mg", "Oral", "Twice daily", "7 days", "Finish the course even if you feel better."),
    "carbocisteine": ("Carbocisteine 375 mg capsule", "750 mg", "Oral", "Three times daily", "4 weeks, then twice daily",
                      "Helps loosen sputum."),
    "paracetamol": ("Paracetamol 1 g tablet", "1 g", "Oral", "Up to 4 times a day", "5 days", "No more than 4 g in 24 hours."),
    "amlodipine5": ("Amlodipine 5 mg tablet", "5 mg", "Oral", "Once daily", "3 months", "Ankle swelling can occur; tell us if it does."),
    "perindopril5": ("Perindopril 5 mg tablet", "5 mg", "Oral", "Once daily in the morning", "3 months",
                     "A blood test for kidney function is planned in 2 weeks."),
    "indapamide": ("Indapamide 1.5 mg prolonged-release tablet", "1.5 mg", "Oral", "Once daily in the morning", "3 months", None),
    "atorva20": ("Atorvastatin 20 mg tablet", "20 mg", "Oral", "Once daily", "Ongoing", "Report unexplained muscle pain."),
    "atorva40": ("Atorvastatin 40 mg tablet", "40 mg", "Oral", "Once daily", "Ongoing", "Report unexplained muscle pain."),
    "aspirin": ("Aspirin 100 mg tablet", "100 mg", "Oral", "Once daily with food", "Ongoing", None),
    "gtn": ("Glyceryl trinitrate 400 mcg spray", "1-2 sprays", "Under the tongue", "When needed for chest pain", "Ongoing",
            "Sit down before use. If pain lasts more than 5 minutes after a second dose, call emergency services."),
    "bisoprolol": ("Bisoprolol 2.5 mg tablet", "2.5 mg", "Oral", "Once daily", "Ongoing", "Do not stop suddenly."),
    "bisoprolol5": ("Bisoprolol 5 mg tablet", "5 mg", "Oral", "Once daily", "Ongoing", "Do not stop suddenly."),
    "furosemide": ("Furosemide 40 mg tablet", "40 mg", "Oral", "Once daily in the morning", "Ongoing",
                   "Weigh yourself each morning; call if your weight rises by 2 kg in 3 days."),
    "spironolactone": ("Spironolactone 25 mg tablet", "25 mg", "Oral", "Once daily", "Ongoing", "Blood test for potassium in 1 week."),
    "sacval": ("Sacubitril/valsartan 49/51 mg tablet", "1 tablet", "Oral", "Twice daily", "Ongoing", "Stand up slowly if you feel dizzy."),
    "dapagliflozin": ("Dapagliflozin 10 mg tablet", "10 mg", "Oral", "Once daily", "Ongoing", "Keep well hydrated."),
    "apixaban": ("Apixaban 5 mg tablet", "5 mg", "Oral", "Twice daily", "Ongoing", "Do not miss doses. Tell any dentist or surgeon you take it."),
    "metformin": ("Metformin 1000 mg tablet", "1000 mg", "Oral", "Twice daily with meals", "Ongoing", None),
    "mometasone": ("Mometasone 50 mcg nasal spray", "2 sprays each nostril", "Nasal", "Once daily", "3 months", "Aim away from the centre of the nose."),
    "omeprazole": ("Omeprazole 20 mg capsule", "20 mg", "Oral", "Once daily before breakfast", "8 weeks", None),
    "nintedanib": ("Nintedanib 150 mg capsule", "150 mg", "Oral", "Twice daily with food", "Ongoing",
                   "Diarrhoea is common; tell us early. Liver blood tests monthly for 3 months."),
    "child_salb": ("Salbutamol 100 mcg inhaler with spacer and mask", "2-4 puffs", "Inhaled (spacer)", "When needed, up to every 4 hours",
                   "Ongoing", "If more than 10 puffs are needed or every 4 hours is not enough, go to the emergency department."),
    "child_pred": ("Prednisolone oral solution 5 mg/5 mL", "1 mg/kg once daily (max 20 mg)", "Oral", "Once daily", "3 days", None),
    "dexa": ("Dexamethasone oral solution", "0.15 mg/kg single dose", "Oral", "Once", "Single dose", "Given in clinic."),
    "beclo_child": ("Beclometasone 100 mcg inhaler with spacer", "1 puff", "Inhaled (spacer)", "Twice daily", "3 months", None),
    "paracetamol_child": ("Paracetamol oral suspension 120 mg/5 mL", "15 mg/kg", "Oral", "Every 6 hours when needed", "3 days",
                          "No more than 4 doses in 24 hours."),
    "apixaban_pe": ("Apixaban 5 mg tablet", "5 mg", "Oral", "Twice daily", "At least 3 months, then review", "Do not miss doses."),
}

# Long-term medicines a patient may ask to refill (key into RX).
REFILLABLE = {"salbutamol", "budform", "budform_mart", "flutsalm", "montelukast", "tiotropium", "umecvil", "triple",
              "amlodipine5", "perindopril5", "indapamide", "atorva20", "atorva40", "aspirin", "bisoprolol", "bisoprolol5",
              "furosemide", "spironolactone", "sacval", "dapagliflozin", "apixaban", "metformin", "mometasone",
              "carbocisteine", "nintedanib", "beclo_child", "child_salb", "apixaban_pe", "gtn", "omeprazole"}

# --------------------------------------------------------------------------- archetypes

def V(key, visit_type, severity, complaints, dx, rx, note, plan, summary, findings, next_steps, warnings,
      follow_up_weeks=None, repeat=False, cardiac=None, bp=None):
    return dict(key=key, visit_type=visit_type, severity=severity, complaints=complaints, dx=dx, rx=rx, note=note,
                plan=plan, summary=summary, findings=findings, next_steps=next_steps, warnings=warnings,
                follow_up_weeks=follow_up_weeks, repeat=repeat, cardiac=cardiac, bp=bp)

RESP_WARN = ("Seek urgent care if you are too breathless to speak in full sentences, your lips look blue or grey, "
             "your reliever does not help or lasts less than 4 hours, or you feel drowsy or confused.")
CHEST_WARN = ("Call emergency services (190 / SAMU) if you have chest pain lasting more than 10 minutes, pain spreading "
              "to the arm, jaw or back, fainting, or sudden severe breathlessness.")
INFECT_WARN = ("Come back or call us if your fever returns after settling, you become more breathless, you cough up "
               "blood, or you feel confused or very drowsy.")
HF_WARN = ("Call us the same day if your weight rises by 2 kg in 3 days, your ankles swell more, you need more pillows "
           "to breathe at night, or you feel faint.")
CHILD_WARN = ("Go to the emergency department if your child is working hard to breathe (ribs sucking in, nostrils "
              "flaring), is too breathless to feed or talk, looks pale or blue, or the inhaler does not help for 4 hours.")

ARCHETYPES = {
    # ------------------------------------------------------------------ asthma (adult)
    "asthma": dict(
        label="Asthma", age=(19, 66), pool={"park": 4, "moreau": 2, "trabelsi": 3, "khelifi": 1}, em_pool={"park": 3, "jaziri": 2},
        base={"spo2": 0, "sbp": (112, 132)},
        context=[("CONDITION", "Asthma", "Diagnosed as an adult; worse in spring and with colds."),
                 ("ALLERGY", "House dust mite", "Sneezing and blocked nose in the bedroom; skin test positive years ago."),
                 ("ALLERGY", "Ibuprofen", "Wheeze within an hour of taking it."),
                 ("SMOKING", "Never smoked", None),
                 ("FAMILY_HISTORY", "Mother has asthma", None),
                 ("QUESTION", "Can I exercise with asthma?", "I would like to start running again.")],
        home=["SPO2", "HEART_RATE"],
        first="new", cycle=["controlled", "seasonal", "exacerbation", "post_exac", "controlled"],
        visits={
            "new": V("new", "CONSULTATION", "mild",
                     ["Recurrent wheeze and night-time cough for several months", "Breathless on stairs and waking at night coughing",
                      "Chest tightness with exercise and in cold air"],
                     [("J45.0", "Predominantly allergic asthma", "CONFIRMED")], ["budform", "salbutamol"],
                     "S: {age}{sx}. {months} months of intermittent wheeze, nocturnal cough 2-3 nights/week, symptoms with cold air and exercise. "
                     "Reliever bought over the counter, used most days. No fever, no weight loss.\n"
                     "O: SpO2 {spo2}% on air, RR {rr}, HR {hr}, BP {sbp}/{dbp}, T {temp}. Scattered expiratory wheeze both bases. "
                     "Spirometry today: FEV1/FVC 0.66, FEV1 74% predicted, +16% after salbutamol.\n"
                     "A: Asthma with reversible obstruction, partly controlled.\n"
                     "P: Start ICS/LABA twice daily, salbutamol as reliever. Inhaler technique taught with placebo device. Written action plan given. Review 6-8 weeks.",
                     "Start inhaled steroid/LABA, written asthma action plan, review in 6-8 weeks.",
                     "You came in with wheeze and a night-time cough. The breathing test showed your airways narrow and then open "
                     "up with the reliever, which fits with asthma.",
                     "Oxygen level {spo2}%. Breathing test: airflow reduced and improved clearly after the reliever inhaler.",
                     "Use the brown/red preventer inhaler twice every day, even when well. Keep the blue reliever for symptoms. "
                     "We will review you in 6-8 weeks.", RESP_WARN, follow_up_weeks=7),
            "controlled": V("controlled", "FOLLOW_UP", "stable",
                            ["Asthma review", "Asthma follow-up, feeling much better", "Routine asthma review and inhaler check"],
                            [("J45.0", "Predominantly allergic asthma, well controlled", "CONFIRMED")], ["budform"],
                            "S: {age}{sx}. Asthma review. Night waking rare, reliever <2x/week, ACT {act}. Adherent to preventer.\n"
                            "O: SpO2 {spo2}%, RR {rr}, HR {hr}, BP {sbp}/{dbp}. Chest clear. Peak flow 92% of best.\n"
                            "A: Asthma well controlled on current step.\nP: Continue. Technique good. Flu vaccine advised. Review 4-6 months.",
                            "Continue current treatment; review in 4-6 months.",
                            "Your asthma is well controlled at the moment.",
                            "Oxygen level {spo2}%, chest clear, asthma control test score {act}/25.",
                            "Carry on with your preventer every day. Have the flu vaccine this autumn. Next review in 4-6 months.",
                            RESP_WARN, follow_up_weeks=20),
            "seasonal": V("seasonal", "FOLLOW_UP", "mild",
                          ["Night cough and blocked nose with the change of season", "More reliever use since the weather changed",
                           "Sneezing, itchy eyes and evening wheeze"],
                          [("J45.0", "Predominantly allergic asthma, partly controlled", "CONFIRMED"),
                           ("J30.3", "Other allergic rhinitis", "CONFIRMED")], ["mometasone", "budform_mart"],
                          "S: {age}{sx}. 3 weeks of rhinitis and evening wheeze, reliever 4-5x/week, waking 2 nights/week.\n"
                          "O: SpO2 {spo2}%, RR {rr}, HR {hr}, BP {sbp}/{dbp}. Mild expiratory wheeze, pale boggy nasal mucosa.\n"
                          "A: Partly controlled asthma with uncontrolled allergic rhinitis.\n"
                          "P: Move to maintenance-and-reliever regimen; add nasal steroid; allergen avoidance advice. Review 6 weeks.",
                          "Switch to maintenance-and-reliever inhaler and add nasal spray; review in 6 weeks.",
                          "Your nose allergy flared with the change of season and this is unsettling your asthma.",
                          "Oxygen level {spo2}%, mild wheeze, inflamed nasal lining.",
                          "Use the same inhaler twice daily and an extra puff when needed. Start the nasal spray every day. Review in 6 weeks.",
                          RESP_WARN, follow_up_weeks=6),
            "exacerbation": V("exacerbation", "EMERGENCY", "moderate",
                              ["Worsening wheeze and breathlessness after a cold", "Asthma attack, reliever not lasting",
                               "Wheeze and breathlessness since last night"],
                              [("J45.9", "Asthma exacerbation, moderate", "CONFIRMED")], ["pred40", "salbutamol"],
                              "S: {age}{sx}. 3 days of coryza then increasing wheeze and breathlessness; reliever every 2-3 h with short relief. "
                              "Able to speak in sentences.\n"
                              "O: On arrival SpO2 {spo2}%, RR {rr}, HR {hr}, T {temp}. Widespread wheeze, no silent chest. PEF 58% of best. "
                              "Salbutamol 5 mg + ipratropium nebulised x3. Repeat SpO2 {spo2_end}%, PEF 76%.\n"
                              "A: Moderate acute asthma, viral trigger. No features of life-threatening asthma.\n"
                              "P: Prednisolone 40 mg 5 days. Discharge with action plan, review in 1 week. Safety-netted.",
                              "Oral steroid 5 days; review within 1 week.",
                              "You had a moderate asthma attack triggered by a cold. You improved well with nebulised treatment.",
                              "Oxygen level {spo2}% on arrival, {spo2_end}% after treatment. No signs of a severe attack.",
                              "Take prednisolone 40 mg each morning for 5 days. Use the reliever as needed and keep the preventer going. "
                              "We will see you within a week.", RESP_WARN, follow_up_weeks=1, repeat=True),
            "post_exac": V("post_exac", "FOLLOW_UP", "mild",
                           ["Review after asthma attack", "Follow-up after emergency visit for asthma"],
                           [("J45.0", "Predominantly allergic asthma, recovering after exacerbation", "CONFIRMED")], ["budform_mart"],
                           "S: {age}{sx}. Seen in emergency last week; completed prednisolone. Much better, reliever 1-2x/day now.\n"
                           "O: SpO2 {spo2}%, RR {rr}, HR {hr}, BP {sbp}/{dbp}. Occasional end-expiratory wheeze. PEF 88% of best.\n"
                           "A: Recovering exacerbation; poor control before the attack.\n"
                           "P: Step up to MART. Check technique and adherence. Action plan updated. Review 6 weeks.",
                           "Step up to maintenance-and-reliever therapy; review 6 weeks.",
                           "You are recovering well from last week's asthma attack.",
                           "Oxygen level {spo2}%, peak flow back to 88% of your best.",
                           "Use the inhaler twice daily plus an extra puff when needed. Your updated action plan is attached to this visit.",
                           RESP_WARN, follow_up_weeks=6),
        }),
    # ------------------------------------------------------------------ COPD
    "copd": dict(
        label="COPD", age=(52, 84), pool={"moreau": 3, "trabelsi": 3, "park": 3, "chaabane": 1}, em_pool={"park": 3, "jaziri": 2},
        base={"spo2": -3, "sbp": (124, 148)},
        context=[("CONDITION", "COPD", "Diagnosed after years of smoker's cough."),
                 ("SMOKING", "Ex-smoker, about 40 pack-years", "Stopped smoking 3 years ago."),
                 ("SMOKING", "Current smoker, 20 per day", "Trying to cut down."),
                 ("MEDICATION", "Tiotropium inhaler", "Once daily."),
                 ("CONDITION", "High blood pressure", None),
                 ("CONCERN", "Getting more breathless on the stairs", None)],
        home=["SPO2", "HEART_RATE", "WEIGHT"],
        first="stable_new", cycle=["stable", "exacerbation", "post_exac", "stable", "rehab", "exacerbation", "post_exac", "stable"],
        visits={
            "stable_new": V("stable_new", "CONSULTATION", "mild",
                            ["Breathless on exertion and morning cough with sputum", "Smoker's cough and shortness of breath walking uphill"],
                            [("J44.9", "Chronic obstructive pulmonary disease", "CONFIRMED")], ["umecvil", "salbutamol"],
                            "S: {age}{sx}. Progressive exertional breathlessness (mMRC 2), daily morning sputum, {smoke}.\n"
                            "O: SpO2 {spo2}%, RR {rr}, HR {hr}, BP {sbp}/{dbp}, T {temp}. Prolonged expiration, reduced breath sounds.\n"
                            "Spirometry: post-bronchodilator FEV1/FVC 0.58, FEV1 61% predicted.\n"
                            "A: COPD, GOLD 2, group B.\nP: LAMA/LABA once daily, reliever PRN, smoking cessation support, vaccines, pulmonary rehab referral.",
                            "LAMA/LABA, smoking cessation, vaccines, pulmonary rehabilitation referral.",
                            "Your breathing test confirmed COPD: the airways are narrowed in a way that does not fully open with a reliever.",
                            "Oxygen level {spo2}%. Breathing test: FEV1 61% of expected.",
                            "Use the new once-daily inhaler every morning. We referred you to pulmonary rehabilitation and to the stop-smoking service. "
                            "Have your flu and pneumococcal vaccines.", RESP_WARN, follow_up_weeks=10),
            "stable": V("stable", "FOLLOW_UP", "mild",
                        ["COPD review", "COPD follow-up, stable", "Routine COPD review and inhaler check"],
                        [("J44.9", "Chronic obstructive pulmonary disease, stable", "CONFIRMED")], ["tiotropium"],
                        "S: {age}{sx}. COPD review. Breathlessness at baseline (mMRC 2), no exacerbation since last visit. Sputum clear.\n"
                        "O: SpO2 {spo2}% on air (baseline), RR {rr}, HR {hr}, BP {sbp}/{dbp}. Quiet chest, no crackles.\n"
                        "A: COPD stable on maintenance therapy.\nP: Continue. Inhaler technique checked. Activity advice. Review 3-4 months.",
                        "Continue maintenance inhaler; review 3-4 months.",
                        "Your COPD is stable.",
                        "Oxygen level {spo2}%, which is your usual level. Chest sounds clear.",
                        "Keep using your inhaler every day and stay active. Next review in 3-4 months.",
                        RESP_WARN, follow_up_weeks=14),
            "exacerbation": V("exacerbation", "EMERGENCY", "severe",
                              ["Worse breathlessness with green sputum", "COPD flare: breathless at rest, more sputum",
                               "Increasing breathlessness and wheeze over 3 days"],
                              [("J44.1", "COPD with acute exacerbation", "CONFIRMED")], ["pred30", "doxy", "salbutamol"],
                              "S: {age}{sx}. 3 days of increased dyspnoea, sputum volume and purulence. No chest pain.\n"
                              "O: Arrival SpO2 {spo2}% on air, RR {rr}, HR {hr}, BP {sbp}/{dbp}, T {temp}. Wheeze throughout, accessory muscle use. "
                              "Controlled O2 88-92% via venturi. Nebulised salbutamol/ipratropium. VBG pH 7.37, pCO2 6.1 kPa. CXR: hyperinflation, no consolidation. "
                              "After treatment SpO2 {spo2_end}% on 28% O2, RR settling.\n"
                              "A: Moderate-severe COPD exacerbation, likely bacterial (Anthonisen type 1). No acidosis.\n"
                              "P: Prednisolone 30 mg 5 days, doxycycline 5 days, nebulisers. Observed 6 h; discharged with early review.",
                              "Steroid and antibiotic course, early review within 1 week.",
                              "You had a flare-up of your COPD (an exacerbation), probably triggered by a chest infection.",
                              "Oxygen level was low on arrival ({spo2}%) and improved to {spo2_end}% with treatment. Chest X-ray showed no pneumonia.",
                              "Take prednisolone 30 mg each morning and the antibiotic for 5 days. Use the reliever as needed. "
                              "We will review you within a week.", RESP_WARN, follow_up_weeks=1, repeat=True),
            "post_exac": V("post_exac", "FOLLOW_UP", "moderate",
                           ["Review after COPD flare-up", "Follow-up after COPD exacerbation"],
                           [("J44.9", "COPD, recovering after exacerbation", "CONFIRMED")], ["triple"],
                           "S: {age}{sx}. Seen last week with exacerbation; completed steroid and antibiotic. Sputum now clear, breathlessness improving.\n"
                           "O: SpO2 {spo2}% on air, RR {rr}, HR {hr}, BP {sbp}/{dbp}. Scattered wheeze.\n"
                           "A: Recovering exacerbation; second event this year.\n"
                           "P: Escalate to single-inhaler triple therapy. Rescue pack plan discussed. Pulmonary rehab re-referral.",
                           "Escalate to triple therapy; rehab referral; review 8 weeks.",
                           "You are recovering from the COPD flare-up, but because this is your second this year we are stepping up treatment.",
                           "Oxygen level {spo2}%, still slightly below your usual.",
                           "Switch to the new once-daily triple inhaler. Keep moving every day. Review in 8 weeks.",
                           RESP_WARN, follow_up_weeks=8),
            "rehab": V("rehab", "FOLLOW_UP", "mild",
                       ["Review after pulmonary rehabilitation", "COPD review, walking further"],
                       [("J44.9", "Chronic obstructive pulmonary disease", "CONFIRMED")], [],
                       "S: {age}{sx}. Completed 8-week pulmonary rehab. Walking distance improved, CAT score down from 22 to 15.\n"
                       "O: SpO2 {spo2}%, RR {rr}, HR {hr}, BP {sbp}/{dbp}. 6-minute walk 380 m, nadir SpO2 91%.\n"
                       "A: Good functional gain.\nP: Maintain home exercise programme. Continue inhalers. Review 4 months.",
                       "Maintain exercise programme; review 4 months.",
                       "Pulmonary rehabilitation has clearly helped: you are walking further with less breathlessness.",
                       "Oxygen level {spo2}% at rest; 6-minute walk 380 metres.",
                       "Keep up the home exercises at least 3 times a week. Continue your inhalers.", RESP_WARN, follow_up_weeks=16),
        }),
    # ------------------------------------------------------------------ post-COVID
    "postcovid": dict(
        label="Post-COVID breathlessness", age=(28, 70), pool={"park": 4, "trabelsi": 2, "haddad": 2}, em_pool={"park": 1},
        base={"spo2": 0, "sbp": (112, 136)},
        context=[("CONDITION", "COVID-19 infection", "Ill for two weeks; not admitted to hospital."),
                 ("CONCERN", "Breathless and tired since COVID", "Struggling to get back to work full time."),
                 ("SMOKING", "Never smoked", None)],
        home=["SPO2", "HEART_RATE"],
        first="assess", cycle=["review", "review_better"],
        visits={
            "assess": V("assess", "CONSULTATION", "mild",
                        ["Breathless and tired since COVID infection", "Persistent breathlessness 3 months after COVID",
                         "Shortness of breath on exertion since COVID"],
                        [("U09.9", "Post COVID-19 condition", "CONFIRMED")], [],
                        "S: {age}{sx}. COVID-19 {months} months ago, managed at home. Since then exertional breathlessness, fatigue, poor concentration. "
                        "No chest pain, no haemoptysis, no calf swelling.\n"
                        "O: SpO2 {spo2}% at rest, RR {rr}, HR {hr}, BP {sbp}/{dbp}. 1-minute sit-to-stand: SpO2 nadir 95%, HR rise 28. Chest clear. "
                        "Spirometry normal. CXR clear. D-dimer and blood count normal.\n"
                        "A: Post-COVID condition with breathing pattern disorder; no evidence of lung damage or PE.\n"
                        "P: Breathing retraining with physiotherapy, paced return to activity. Review 8 weeks.",
                        "Physiotherapy breathing retraining and paced activity; review 8 weeks.",
                        "Your symptoms fit with post-COVID condition. Tests today did not show lung damage or a blood clot.",
                        "Oxygen level {spo2}% at rest and stayed normal on exercise. Breathing test and chest X-ray normal.",
                        "Start the breathing physiotherapy programme and increase activity gradually (about 10% a week). Review in 8 weeks.",
                        RESP_WARN, follow_up_weeks=8),
            "review": V("review", "FOLLOW_UP", "stable",
                        ["Post-COVID follow-up", "Review of breathlessness after COVID"],
                        [("U09.9", "Post COVID-19 condition, improving", "CONFIRMED")], [],
                        "S: {age}{sx}. Attending breathing physio, fewer episodes of air hunger. Fatigue persists after busy days.\n"
                        "O: SpO2 {spo2}%, RR {rr}, HR {hr}, BP {sbp}/{dbp}. Nijmegen score down from 31 to 19.\n"
                        "A: Improving post-COVID condition.\nP: Continue physio and pacing. Graded return to full-time work.",
                        "Continue physiotherapy and pacing; graded return to work.",
                        "You are improving steadily.",
                        "Oxygen level {spo2}%; breathing questionnaire score much improved.",
                        "Continue the breathing exercises and pacing. Increase working hours step by step.", RESP_WARN, follow_up_weeks=10),
            "review_better": V("review_better", "FOLLOW_UP", "stable",
                               ["Post-COVID review, nearly back to normal", "Final post-COVID follow-up"],
                               [("U09.9", "Post COVID-19 condition, resolving", "CONFIRMED")], [],
                               "S: {age}{sx}. Back at work full time, exercising 3x/week, occasional tiredness only.\n"
                               "O: SpO2 {spo2}%, RR {rr}, HR {hr}, BP {sbp}/{dbp}.\nA: Largely recovered.\nP: Discharge from clinic follow-up; open access if symptoms return.",
                               "Discharge from routine follow-up.",
                               "You have largely recovered.", "Oxygen level {spo2}%, normal examination.",
                               "No routine follow-up needed. Message us if symptoms come back.", RESP_WARN),
        }),
    # ------------------------------------------------------------------ community-acquired pneumonia
    "pneumonia": dict(
        label="Pneumonia", age=(24, 86), pool={"park": 3, "haddad": 2, "moreau": 1, "khelifi": 1}, em_pool={"park": 3, "jaziri": 3},
        base={"spo2": 0, "sbp": (114, 138)},
        context=[("ALLERGY", "Penicillin", "Rash as a child."), ("SMOKING", "Never smoked", None),
                 ("CONDITION", "Type 2 diabetes", "Diet controlled."), ("SMOKING", "Ex-smoker", "Stopped 10 years ago.")],
        home=["TEMPERATURE", "SPO2"],
        first="acute", cycle=["followup"], max_visits=3,
        visits={
            "acute": V("acute", "EMERGENCY", "febrile",
                       ["Fever, cough and pain on breathing in", "High temperature and productive cough for 4 days",
                        "Fever, shivers and breathlessness"],
                       [("J18.9", "Community-acquired pneumonia", "CONFIRMED")], ["coamox", "paracetamol"],
                       "S: {age}{sx}. 4 days of fever, rigors, productive cough with rusty sputum, right-sided pleuritic pain.\n"
                       "O: T {temp}, SpO2 {spo2}% on air, RR {rr}, HR {hr}, BP {sbp}/{dbp}. Bronchial breathing and crackles right base. "
                       "CXR: right lower lobe consolidation. CRP 168. CURB-65 score 1.\n"
                       "A: Community-acquired pneumonia, low severity, suitable for home treatment.\n"
                       "P: Oral antibiotic 7 days, antipyretics, fluids. Repeat obs before discharge: SpO2 {spo2_end}%. Review 48-72 h by phone, clinic 6 weeks.",
                       "Oral antibiotics 7 days; phone review 48-72 h; clinic and chest X-ray in 6 weeks.",
                       "You have a chest infection in the lower right lung (pneumonia). It is safe to treat at home with tablets.",
                       "Temperature {temp} C, oxygen level {spo2}%. Chest X-ray showed infection in the right lower lung.",
                       "Take the antibiotic for the full 7 days, rest and drink plenty. We will phone you in 2-3 days and see you in 6 weeks with a repeat X-ray.",
                       INFECT_WARN, follow_up_weeks=6, repeat=True),
            "followup": V("followup", "FOLLOW_UP", "stable",
                          ["Follow-up after pneumonia with repeat chest X-ray", "Pneumonia follow-up"],
                          [("J18.9", "Community-acquired pneumonia, resolved", "CONFIRMED")], [],
                          "S: {age}{sx}. Completed antibiotics. Cough settling, energy returning.\n"
                          "O: SpO2 {spo2}%, RR {rr}, HR {hr}, T {temp}, BP {sbp}/{dbp}. Chest clear. Repeat CXR: consolidation resolved.\n"
                          "A: Resolved pneumonia.\nP: No further follow-up. Vaccination advice.",
                          "Discharged; pneumococcal and flu vaccines advised.",
                          "Your pneumonia has cleared.",
                          "Oxygen level {spo2}%, chest clear, repeat X-ray normal.",
                          "No further appointments needed. We recommend the pneumococcal and flu vaccines.", INFECT_WARN),
        }),
    # ------------------------------------------------------------------ hypertension
    "htn": dict(
        label="Hypertension", age=(38, 80), pool={"benammar": 3, "mejri": 1, "chaabane": 3, "haddad": 2, "khelifi": 2}, em_pool={"jaziri": 1},
        base={"spo2": 0, "sbp": (152, 172), "treated": True},
        context=[("CONDITION", "High blood pressure", None), ("FAMILY_HISTORY", "Father had a stroke at 68", None),
                 ("SMOKING", "Never smoked", None), ("MEDICATION", "Amlodipine", "5 mg in the morning."),
                 ("QUESTION", "How much salt is too much?", None)],
        home=["HEART_RATE", "WEIGHT"],
        first="new", cycle=["titration", "controlled", "controlled", "annual"],
        visits={
            "new": V("new", "CONSULTATION", "cardiac",
                     ["Raised blood pressure found at the pharmacy", "High blood pressure readings at home", "Headaches and high blood pressure"],
                     [("I10", "Essential (primary) hypertension", "CONFIRMED")], ["amlodipine5"],
                     "S: {age}{sx}. Home readings average 158/96 over 2 weeks. Occasional morning headache. No chest pain or visual symptoms.\n"
                     "O: BP {sbp}/{dbp} (repeat {sbp2}/{dbp2}), HR {hr}, SpO2 {spo2}%, BMI 29. Fundi normal. ECG: sinus rhythm, no LVH.\n"
                     "Bloods: creatinine normal, urine ACR normal, total cholesterol {chol} mg/dL.\n"
                     "A: Stage 2 essential hypertension.\nP: Start amlodipine 5 mg. Lifestyle: salt <5 g/day, weight, activity. Home BP diary. Review 4 weeks.",
                     "Start amlodipine; salt reduction; home blood pressure diary; review 4 weeks.",
                     "Your blood pressure is consistently high (hypertension). Your heart tracing and kidney tests are normal.",
                     "Blood pressure {sbp}/{dbp} in clinic. Heart tracing (ECG) normal. Cholesterol {chol} mg/dL.",
                     "Start amlodipine 5 mg each morning. Cut down on salt and keep a home blood pressure diary for 4 weeks.",
                     CHEST_WARN, follow_up_weeks=4, bp="high"),
            "titration": V("titration", "FOLLOW_UP", "cardiac",
                           ["Blood pressure follow-up", "Review of home blood pressure diary"],
                           [("I10", "Essential (primary) hypertension, not yet at target", "CONFIRMED")], ["perindopril5"],
                           "S: {age}{sx}. Tolerating amlodipine, mild ankle swelling. Home average 146/90.\n"
                           "O: BP {sbp}/{dbp}, HR {hr}, SpO2 {spo2}%.\nA: Improved but above target (<130/80).\n"
                           "P: Add perindopril 5 mg. U&E in 2 weeks. Review 6 weeks.",
                           "Add perindopril; kidney blood test in 2 weeks; review 6 weeks.",
                           "Your blood pressure has come down but is not yet at target.",
                           "Blood pressure {sbp}/{dbp}.", "Add perindopril 5 mg each morning and have a blood test in 2 weeks.",
                           CHEST_WARN, follow_up_weeks=6, bp="mid"),
            "controlled": V("controlled", "FOLLOW_UP", "cardiac",
                            ["Blood pressure review", "Hypertension follow-up, home readings better"],
                            [("I10", "Essential (primary) hypertension, controlled", "CONFIRMED")], [],
                            "S: {age}{sx}. Home average 128/78. No side effects.\n"
                            "O: BP {sbp}/{dbp}, HR {hr}, SpO2 {spo2}%. Potassium and creatinine stable.\n"
                            "A: Hypertension at target.\nP: Continue current regimen. Review 6 months.",
                            "Continue treatment; review in 6 months.",
                            "Your blood pressure is now at target.", "Blood pressure {sbp}/{dbp}; kidney tests stable.",
                            "Keep taking your tablets every day. Next review in 6 months.", CHEST_WARN, follow_up_weeks=24, bp="ok"),
            "annual": V("annual", "FOLLOW_UP", "cardiac",
                        ["Annual blood pressure and cholesterol review", "Yearly cardiovascular check"],
                        [("I10", "Essential (primary) hypertension, controlled", "CONFIRMED"),
                         ("E78.0", "Pure hypercholesterolaemia", "CONFIRMED")], ["atorva20"],
                        "S: {age}{sx}. Annual review. Adherent, active.\n"
                        "O: BP {sbp}/{dbp}, HR {hr}, SpO2 {spo2}%. Total cholesterol {chol} mg/dL, LDL 152. 10-year CV risk moderate-high.\n"
                        "A: Controlled hypertension; hypercholesterolaemia.\nP: Start atorvastatin 20 mg. Lipids in 3 months.",
                        "Start statin; lipid check 3 months.",
                        "Your blood pressure is controlled. Your cholesterol is high enough that a statin is recommended.",
                        "Blood pressure {sbp}/{dbp}. Total cholesterol {chol} mg/dL.",
                        "Start atorvastatin 20 mg once a day. Repeat cholesterol test in 3 months.", CHEST_WARN, follow_up_weeks=12, bp="ok"),
        }),
    # ------------------------------------------------------------------ chest pain work-up
    "chestpain": dict(
        label="Chest pain", age=(36, 78), pool={"benammar": 3, "mejri": 2}, em_pool={"jaziri": 3, "park": 2},
        base={"spo2": 0, "sbp": (128, 152)},
        context=[("FAMILY_HISTORY", "Father had a heart attack at 59", None), ("SMOKING", "Current smoker, 15 per day", None),
                 ("CONDITION", "High cholesterol", None), ("SMOKING", "Ex-smoker", "Stopped 5 years ago."),
                 ("CONCERN", "Worried about my heart", None)],
        home=["HEART_RATE"],
        first="ed", cycle=["consult", "stress_review", "cardio_followup"], max_visits=4,
        visits={
            "ed": V("ed", "EMERGENCY", "cardiac",
                    ["Central chest tightness on exertion", "Chest pain at rest this morning", "Left-sided chest pain and sweating"],
                    [("R07.4", "Chest pain, unspecified", "CONFIRMED")], ["aspirin", "gtn"],
                    "S: {age}{sx}. Central tightness for 20 min while walking uphill, eased with rest. {smoke}. FHx premature CAD.\n"
                    "O: BP {sbp}/{dbp}, HR {hr}, SpO2 {spo2}%, RR {rr}, T {temp}. Normal heart sounds, chest clear. "
                    "ECG: sinus rhythm, no acute ST change. hs-troponin 0 h and 1 h below the rule-out threshold.\n"
                    "A: Chest pain, acute coronary syndrome ruled out; possible stable angina.\n"
                    "P: Aspirin, GTN spray. Urgent cardiology review and exercise test within 2 weeks.",
                    "Aspirin and GTN spray; urgent cardiology review with exercise test.",
                    "Tests today did not show a heart attack. Your pain could still come from the heart's arteries, so we arranged a cardiology review.",
                    "Heart tracing (ECG) and two blood tests for heart damage were normal. Blood pressure {sbp}/{dbp}.",
                    "Take aspirin 100 mg daily and use the GTN spray if the pain returns. Cardiology will see you within 2 weeks.",
                    CHEST_WARN, follow_up_weeks=2, repeat=True, cardiac="ed"),
            "consult": V("consult", "CONSULTATION", "cardiac",
                         ["Cardiology review of exertional chest pain", "Chest tightness on exertion, referred from emergency"],
                         [("I20.9", "Angina pectoris, under evaluation", "WORKING")], ["atorva40", "bisoprolol"],
                         "S: {age}{sx}. Exertional chest tightness 2-3x/week, relieved by rest within 5 min. No rest pain since ED visit.\n"
                         "O: BP {sbp}/{dbp}, HR {hr}, SpO2 {spo2}%. Normal exam. Total cholesterol {chol} mg/dL.\n"
                         "A: Typical angina likely. \nP: Bisoprolol, high-intensity statin, continue aspirin. Exercise ECG booked.",
                         "Bisoprolol and statin; exercise ECG booked.",
                         "Your symptoms are typical of angina (narrowed heart arteries). We started medicines to protect your heart and booked an exercise test.",
                         "Blood pressure {sbp}/{dbp}, cholesterol {chol} mg/dL, normal heart examination.",
                         "Take bisoprolol and atorvastatin every day, continue aspirin, and keep the GTN spray with you.",
                         CHEST_WARN, follow_up_weeks=3, cardiac="consult"),
            "stress_review": V("stress_review", "FOLLOW_UP", "cardiac",
                               ["Exercise test results review", "Review after treadmill test"],
                               [("I20.8", "Stable angina", "CONFIRMED")], [],
                               "S: {age}{sx}. Fewer episodes on bisoprolol.\n"
                               "O: BP {sbp}/{dbp}, HR {hr}. Exercise ECG (Bruce): {met} METs, max HR {maxhr}, {stdep} mm horizontal ST depression in V4-V6 at stage 3, "
                               "{angina_txt}.\nA: Positive exercise test, stable angina.\nP: CT coronary angiography requested. Optimise medical therapy.",
                               "CT coronary angiography; optimise medicines.",
                               "The exercise test showed changes that fit with narrowed heart arteries. A CT scan of the heart arteries is the next step.",
                               "Exercise test: changes on the heart tracing at peak effort; maximum heart rate {maxhr}.",
                               "Continue your medicines. We will contact you with the CT appointment.", CHEST_WARN, follow_up_weeks=6,
                               cardiac="clinic"),
            "cardio_followup": V("cardio_followup", "FOLLOW_UP", "cardiac",
                                 ["Angina follow-up", "Cardiology follow-up after CT coronary scan"],
                                 [("I25.1", "Atherosclerotic heart disease", "CONFIRMED")], [],
                                 "S: {age}{sx}. Angina infrequent. CT coronary angiography: moderate non-obstructive plaque LAD.\n"
                                 "O: BP {sbp}/{dbp}, HR {hr}, SpO2 {spo2}%.\nA: Non-obstructive coronary disease, symptoms controlled.\n"
                                 "P: Continue aspirin, statin, beta-blocker. Lifestyle. Review 6 months.",
                                 "Continue secondary prevention; review 6 months.",
                                 "The scan showed some fatty build-up in one heart artery, but no severe narrowing. Medicines are the right treatment.",
                                 "Blood pressure {sbp}/{dbp}; CT scan: moderate non-blocking plaque.",
                                 "Continue aspirin, atorvastatin and bisoprolol. Stay active and smoke-free.", CHEST_WARN, follow_up_weeks=24),
        }),
    # ------------------------------------------------------------------ heart failure
    "hf": dict(
        label="Heart failure", age=(58, 88), pool={"mejri": 4, "benammar": 1, "chaabane": 2}, em_pool={"jaziri": 2, "park": 1},
        base={"spo2": -1, "sbp": (118, 142)},
        context=[("CONDITION", "Heart failure", "Weak heart pump found on echo."), ("CONDITION", "High blood pressure", None),
                 ("MEDICATION", "Furosemide", "40 mg each morning."), ("ALLERGY", "No known drug allergies", None)],
        home=["WEIGHT", "HEART_RATE", "SPO2"],
        first="new", cycle=["titrate", "stable", "decomp", "stable"],
        visits={
            "new": V("new", "CONSULTATION", "hf_decomp",
                     ["Breathless lying flat and swollen ankles", "Ankle swelling and breathlessness for a month"],
                     [("I50.0", "Congestive heart failure", "CONFIRMED")], ["furosemide", "bisoprolol", "sacval", "dapagliflozin"],
                     "S: {age}{sx}. 4 weeks progressive exertional dyspnoea, orthopnoea (3 pillows), ankle swelling.\n"
                     "O: BP {sbp}/{dbp}, HR {hr}, SpO2 {spo2}%, RR {rr}. JVP raised, bibasal crackles, pitting oedema to mid-shin. "
                     "NT-proBNP 2840. Echo: LVEF 32%, dilated LV.\nA: Heart failure with reduced ejection fraction, NYHA III.\n"
                     "P: Furosemide, start guideline therapy (beta-blocker, ARNI, SGLT2i). Daily weights. Heart failure nurse follow-up.",
                     "Diuretic plus heart failure medicines; daily weights; review 2 weeks.",
                     "Your heart pump is weaker than normal (heart failure), which is why fluid built up in your lungs and legs.",
                     "Oxygen level {spo2}%, fluid at the lung bases and in both legs. Echo: heart pumping at 32% (normal is over 50%).",
                     "Take the four new medicines as listed. Weigh yourself every morning and write it down. We will see you in 2 weeks.",
                     HF_WARN, follow_up_weeks=2),
            "titrate": V("titrate", "FOLLOW_UP", "cardiac",
                         ["Heart failure medicine review", "Heart failure follow-up, less breathless"],
                         [("I50.0", "Congestive heart failure, improving", "CONFIRMED")], ["bisoprolol5"],
                         "S: {age}{sx}. Weight down 4 kg, sleeping on 1 pillow. Mild dizziness on standing.\n"
                         "O: BP {sbp}/{dbp}, HR {hr}, SpO2 {spo2}%. JVP normal, trace oedema. K 4.6, creatinine stable.\n"
                         "A: HFrEF, euvolaemic.\nP: Uptitrate bisoprolol to 5 mg. Continue others. Review 4 weeks.",
                         "Increase bisoprolol; review 4 weeks.",
                         "You have improved: the extra fluid is gone.", "Blood pressure {sbp}/{dbp}, heart rate {hr}, no fluid on the lungs.",
                         "Bisoprolol goes up to 5 mg. Keep weighing yourself daily.", HF_WARN, follow_up_weeks=4),
            "stable": V("stable", "FOLLOW_UP", "cardiac",
                        ["Heart failure clinic review", "Heart failure follow-up, stable"],
                        [("I50.0", "Congestive heart failure, stable", "CONFIRMED")], [],
                        "S: {age}{sx}. Stable weights, NYHA II.\nO: BP {sbp}/{dbp}, HR {hr}, SpO2 {spo2}%. Euvolaemic.\n"
                        "A: Stable HFrEF on optimal therapy.\nP: Repeat echo in 3 months. Continue.",
                        "Continue therapy; echo in 3 months.", "Your heart failure is stable.",
                        "Blood pressure {sbp}/{dbp}, heart rate {hr}.", "Continue all medicines and daily weights.", HF_WARN, follow_up_weeks=12),
            "decomp": V("decomp", "EMERGENCY", "hf_decomp",
                        ["Weight up 3 kg and more breathless", "Breathless at night and swollen legs again"],
                        [("I50.0", "Acute decompensated heart failure", "CONFIRMED")], ["furosemide"],
                        "S: {age}{sx}. Weight up 3 kg in 5 days after salty meals at a family event, orthopnoea.\n"
                        "O: BP {sbp}/{dbp}, HR {hr}, SpO2 {spo2}%, RR {rr}. Crackles both bases, oedema to knees. IV furosemide 80 mg given; "
                        "repeat SpO2 {spo2_end}%, good diuresis.\nA: Decompensated HFrEF, dietary trigger.\n"
                        "P: Double oral furosemide for 3 days, then usual dose. Salt and fluid advice. Review 1 week.",
                        "Double diuretic 3 days; review 1 week.",
                        "Fluid built up again, most likely after salty food. The water tablet given here helped quickly.",
                        "Oxygen level {spo2}% on arrival, {spo2_end}% after treatment.",
                        "Take two furosemide tablets each morning for 3 days, then back to one. Weigh yourself daily.",
                        HF_WARN, follow_up_weeks=1, repeat=True),
        }),
    # ------------------------------------------------------------------ atrial fibrillation
    "af": dict(
        label="Atrial fibrillation", age=(55, 85), pool={"benammar": 3, "mejri": 3}, em_pool={"jaziri": 2},
        base={"spo2": 0, "sbp": (126, 148)},
        context=[("CONDITION", "Irregular heartbeat (atrial fibrillation)", None), ("MEDICATION", "Apixaban", "5 mg twice a day."),
                 ("CONCERN", "Palpitations at night", None)],
        home=["HEART_RATE"],
        first="new", cycle=["review", "review"],
        visits={
            "new": V("new", "EMERGENCY", "af_fast",
                     ["Palpitations and breathlessness since this morning", "Fast irregular heartbeat"],
                     [("I48.0", "Paroxysmal atrial fibrillation", "CONFIRMED")], ["bisoprolol", "apixaban"],
                     "S: {age}{sx}. Sudden palpitations 6 h ago with mild breathlessness. No chest pain or syncope.\n"
                     "O: HR {hr} irregularly irregular, BP {sbp}/{dbp}, SpO2 {spo2}%. ECG: AF with fast ventricular response. "
                     "TSH normal. CHA2DS2-VASc 3.\nA: New AF, haemodynamically stable.\n"
                     "P: Rate control with bisoprolol, anticoagulation with apixaban. Echo and cardiology review.",
                     "Rate control and anticoagulation; echo; cardiology review.",
                     "Your heart is beating fast and irregularly (atrial fibrillation). This is common and treatable.",
                     "Heart rate {hr} and irregular; heart tracing confirmed atrial fibrillation.",
                     "Take bisoprolol once daily and apixaban twice daily, every day, to prevent clots. Cardiology will see you.",
                     CHEST_WARN, follow_up_weeks=3, repeat=True),
            "review": V("review", "FOLLOW_UP", "cardiac",
                        ["Atrial fibrillation review", "Heart rhythm follow-up"],
                        [("I48.0", "Paroxysmal atrial fibrillation, rate controlled", "CONFIRMED")], [],
                        "S: {age}{sx}. Occasional short palpitations. Adherent to apixaban, no bleeding.\n"
                        "O: HR {hr} regular, BP {sbp}/{dbp}, SpO2 {spo2}%. Echo: normal LV, mild LA dilatation.\n"
                        "A: Paroxysmal AF, rate controlled, anticoagulated.\nP: Continue. Annual renal function and blood count.",
                        "Continue rate control and anticoagulation.", "Your heart rhythm is well controlled.",
                        "Heart rate {hr}, regular today.", "Keep taking apixaban twice a day without missing doses.", CHEST_WARN, follow_up_weeks=16),
        }),
    # ------------------------------------------------------------------ sleep apnoea
    "osa": dict(
        label="Obstructive sleep apnoea", age=(34, 72), pool={"trabelsi": 3, "moreau": 2}, em_pool={},
        base={"spo2": -1, "sbp": (130, 150)},
        context=[("CONCERN", "Loud snoring and daytime sleepiness", "My partner says I stop breathing at night."),
                 ("CONDITION", "Overweight", None), ("CONDITION", "High blood pressure", None)],
        home=["WEIGHT"],
        first="new", cycle=["cpap", "cpap_ok"], max_visits=3,
        visits={
            "new": V("new", "CONSULTATION", "stable",
                     ["Loud snoring and falling asleep during the day", "Daytime sleepiness and witnessed breathing pauses"],
                     [("G47.3", "Obstructive sleep apnoea, suspected", "WORKING")], [],
                     "S: {age}{sx}. Loud snoring, witnessed apnoeas, Epworth 15. Morning headaches.\n"
                     "O: BMI 33, neck 43 cm, BP {sbp}/{dbp}, SpO2 {spo2}%, HR {hr}. Crowded oropharynx.\n"
                     "A: Probable moderate OSA.\nP: Home sleep study. Driving advice given.",
                     "Home sleep study; driving advice.",
                     "Your symptoms suggest obstructive sleep apnoea: the throat closes repeatedly during sleep.",
                     "Sleepiness score 15/24 (high). Blood pressure {sbp}/{dbp}.",
                     "We will lend you a home sleep-study device. Do not drive if you feel sleepy.", RESP_WARN, follow_up_weeks=4),
            "cpap": V("cpap", "FOLLOW_UP", "stable",
                      ["Sleep study results", "Review of home sleep study"],
                      [("G47.3", "Obstructive sleep apnoea, moderate", "CONFIRMED")], [],
                      "S: {age}{sx}. Sleep study: AHI 27/h, ODI 24/h, nadir SpO2 81%.\n"
                      "O: BP {sbp}/{dbp}, HR {hr}, SpO2 {spo2}%.\nA: Moderate OSA, symptomatic.\nP: Start auto-CPAP. Mask fitting. Weight management.",
                      "Start CPAP; mask fitting; review 6 weeks.",
                      "The sleep study confirmed moderate sleep apnoea (27 breathing pauses per hour).",
                      "Sleep study: 27 events per hour, lowest oxygen 81% during sleep.",
                      "Start the CPAP machine every night. The technician will fit your mask this week.", RESP_WARN, follow_up_weeks=6),
            "cpap_ok": V("cpap_ok", "FOLLOW_UP", "stable",
                         ["CPAP follow-up", "Sleep apnoea review on CPAP"],
                         [("G47.3", "Obstructive sleep apnoea, treated", "CONFIRMED")], [],
                         "S: {age}{sx}. Using CPAP 6.5 h/night (download), Epworth now 6.\nO: BP {sbp}/{dbp}, HR {hr}. Residual AHI 2.1.\n"
                         "A: OSA well treated.\nP: Continue CPAP. Annual review.",
                         "Continue CPAP; annual review.", "CPAP is working well for you.",
                         "Machine data: 6.5 hours a night, almost no breathing pauses left.", "Keep using CPAP every night.", RESP_WARN, follow_up_weeks=40),
        }),
    # ------------------------------------------------------------------ interstitial lung disease
    "ild": dict(
        label="Pulmonary fibrosis", age=(58, 82), pool={"moreau": 2, "trabelsi": 2}, em_pool={"park": 1},
        base={"spo2": -3, "sbp": (120, 142)},
        context=[("CONDITION", "Pulmonary fibrosis", "Diagnosed after CT scan."), ("SMOKING", "Ex-smoker", None),
                 ("CONCERN", "Dry cough that never stops", None)],
        home=["SPO2", "WEIGHT"],
        first="new", cycle=["antifib", "review", "review"],
        visits={
            "new": V("new", "CONSULTATION", "mild",
                     ["Dry cough and breathlessness for a year", "Progressive breathlessness and dry cough"],
                     [("J84.1", "Idiopathic pulmonary fibrosis, probable", "WORKING")], [],
                     "S: {age}{sx}. 12 months progressive exertional dyspnoea, dry cough. No joint symptoms, no exposures of note.\n"
                     "O: SpO2 {spo2}% at rest, RR {rr}, HR {hr}, BP {sbp}/{dbp}. Fine bibasal 'velcro' crackles, finger clubbing.\n"
                     "A: Probable fibrotic ILD.\nP: HRCT, full lung function with DLCO, autoimmune screen. MDT discussion.",
                     "HRCT, lung function and blood tests; multidisciplinary discussion.",
                     "We heard crackles at the bottom of both lungs that suggest scarring (fibrosis). More tests are needed to confirm.",
                     "Oxygen level {spo2}% at rest; fine crackles at both lung bases.",
                     "You will have a detailed CT scan and breathing tests. We will discuss the results as a team and see you after.",
                     RESP_WARN, follow_up_weeks=5),
            "antifib": V("antifib", "FOLLOW_UP", "mild",
                         ["Results of CT scan and lung function", "Pulmonary fibrosis treatment discussion"],
                         [("J84.1", "Idiopathic pulmonary fibrosis", "CONFIRMED")], ["nintedanib"],
                         "S: {age}{sx}. MDT: UIP pattern on HRCT, negative autoimmune screen. FVC 71%, DLCO 48%.\n"
                         "O: SpO2 {spo2}%, HR {hr}, RR {rr}.\nA: IPF.\nP: Start nintedanib. LFTs monthly. Pulmonary rehab. Oxygen assessment if desaturation.",
                         "Start antifibrotic; monthly liver tests; rehab referral.",
                         "The team agreed your scan shows idiopathic pulmonary fibrosis. A medicine can slow the scarring.",
                         "Lung capacity 71% of expected; gas transfer 48%.",
                         "Start nintedanib with food twice daily. Monthly blood tests for 3 months.", RESP_WARN, follow_up_weeks=8),
            "review": V("review", "FOLLOW_UP", "mild",
                        ["Pulmonary fibrosis review", "IPF follow-up and lung function"],
                        [("J84.1", "Idiopathic pulmonary fibrosis, stable", "CONFIRMED")], [],
                        "S: {age}{sx}. Tolerating nintedanib with loperamide as needed.\nO: SpO2 {spo2}%, HR {hr}, RR {rr}, BP {sbp}/{dbp}. FVC stable.\n"
                        "A: Stable IPF.\nP: Continue. Review 3 months.",
                        "Continue antifibrotic; review 3 months.", "Your lung function is stable on treatment.",
                        "Oxygen level {spo2}%, lung capacity stable.", "Continue nintedanib and the exercise programme.", RESP_WARN, follow_up_weeks=12),
        }),
    # ------------------------------------------------------------------ bronchiectasis
    "bronchiectasis": dict(
        label="Bronchiectasis", age=(40, 78), pool={"trabelsi": 3, "moreau": 2}, em_pool={"park": 1},
        base={"spo2": -1, "sbp": (116, 138)},
        context=[("CONDITION", "Bronchiectasis", "Since severe pneumonia in childhood."), ("CONCERN", "Coughing up a lot of phlegm every morning", None)],
        home=["SPO2", "TEMPERATURE"],
        first="new", cycle=["flare", "review", "review"],
        visits={
            "new": V("new", "CONSULTATION", "mild", ["Daily cough with large amounts of sputum", "Recurrent chest infections"],
                     [("J47", "Bronchiectasis", "CONFIRMED")], ["carbocisteine"],
                     "S: {age}{sx}. Daily productive cough (half a cup), 4 courses of antibiotics last year.\n"
                     "O: SpO2 {spo2}%, RR {rr}, HR {hr}, BP {sbp}/{dbp}. Coarse crackles right lower zone. CT: cylindrical bronchiectasis RLL.\n"
                     "A: Bronchiectasis.\nP: Airway clearance physio (ACBT), mucolytic, sputum culture, vaccines.",
                     "Airway clearance physiotherapy, mucolytic, sputum culture.",
                     "The CT scan showed widened airways in the lower right lung (bronchiectasis), where phlegm collects.",
                     "Oxygen level {spo2}%; crackles at the right base.", "Do the airway clearance exercises twice daily and take carbocisteine.",
                     INFECT_WARN, follow_up_weeks=8),
            "flare": V("flare", "FOLLOW_UP", "moderate", ["More sputum, darker colour, low fever", "Chest infection flare"],
                       [("J47", "Bronchiectasis with infective exacerbation", "CONFIRMED")], ["clari"],
                       "S: {age}{sx}. 4 days increased sputum, green, low-grade fever.\nO: T {temp}, SpO2 {spo2}%, RR {rr}, HR {hr}.\n"
                       "A: Infective exacerbation.\nP: 14 days clarithromycin per previous culture. Increase airway clearance.",
                       "Antibiotic course; more frequent airway clearance.",
                       "You have a chest infection on top of bronchiectasis.", "Temperature {temp} C, oxygen level {spo2}%.",
                       "Take the antibiotic for the full course and do airway clearance 3 times a day.", INFECT_WARN, follow_up_weeks=4),
            "review": V("review", "FOLLOW_UP", "stable", ["Bronchiectasis review", "Bronchiectasis follow-up"],
                        [("J47", "Bronchiectasis, stable", "CONFIRMED")], [],
                        "S: {age}{sx}. Sputum back to baseline.\nO: SpO2 {spo2}%, RR {rr}, HR {hr}, BP {sbp}/{dbp}.\nA: Stable.\nP: Continue clearance routine.",
                        "Continue routine.", "Your bronchiectasis is stable.", "Oxygen level {spo2}%.",
                        "Keep up the daily airway clearance.", INFECT_WARN, follow_up_weeks=16),
        }),
    # ------------------------------------------------------------------ pulmonary embolism follow-up
    "pe": dict(
        label="Pulmonary embolism", age=(30, 74), pool={"park": 3, "trabelsi": 1}, em_pool={"park": 2, "jaziri": 2},
        base={"spo2": 0, "sbp": (116, 138)},
        context=[("CONDITION", "Blood clot in the lungs", "Treated with blood thinners."), ("SURGERY_HISTORY", "Knee arthroscopy", "Two weeks before the clot.")],
        home=["SPO2", "HEART_RATE"],
        first="acute", cycle=["review", "stop"], max_visits=3,
        visits={
            "acute": V("acute", "EMERGENCY", "moderate", ["Sudden breathlessness and sharp chest pain", "Breathless and right-sided chest pain after surgery"],
                       [("I26.9", "Pulmonary embolism without acute cor pulmonale", "CONFIRMED")], ["apixaban_pe"],
                       "S: {age}{sx}. Sudden pleuritic chest pain and dyspnoea 2 weeks after knee arthroscopy.\n"
                       "O: SpO2 {spo2}%, HR {hr}, RR {rr}, BP {sbp}/{dbp}, T {temp}. Wells 6. CTPA: segmental PE right lower lobe, no RV strain. Troponin normal.\n"
                       "A: Provoked PE, low risk (sPESI 0).\nP: Apixaban, outpatient management, review 3 weeks.",
                       "Apixaban; outpatient care; review 3 weeks.",
                       "You have a blood clot in the lung (pulmonary embolism), most likely linked to your recent knee operation. It is small and your heart is not strained.",
                       "Oxygen level {spo2}%, heart rate {hr}. CT scan confirmed a clot in the right lower lung.",
                       "Take apixaban exactly as prescribed for at least 3 months.", CHEST_WARN, follow_up_weeks=3, repeat=True),
            "review": V("review", "FOLLOW_UP", "stable", ["Follow-up after blood clot in the lung", "PE follow-up on anticoagulation"],
                        [("I26.9", "Pulmonary embolism, on treatment", "CONFIRMED")], [],
                        "S: {age}{sx}. Breathing back to normal, no bleeding.\nO: SpO2 {spo2}%, HR {hr}, RR {rr}, BP {sbp}/{dbp}.\nA: Recovering provoked PE.\n"
                        "P: Complete 3 months apixaban then stop.", "Complete 3 months of apixaban.",
                        "You have recovered well.", "Oxygen level {spo2}%, heart rate {hr}.", "Finish 3 months of apixaban, then we review stopping.",
                        CHEST_WARN, follow_up_weeks=9),
            "stop": V("stop", "FOLLOW_UP", "stable", ["End of anticoagulation review", "Review before stopping blood thinner"],
                      [("Z86.7", "Personal history of pulmonary embolism", "CONFIRMED")], [],
                      "S: {age}{sx}. 3 months completed, asymptomatic.\nO: SpO2 {spo2}%, HR {hr}.\nA: Provoked PE, treatment complete.\nP: Stop apixaban. Advice for future flights/surgery.",
                      "Stop anticoagulation; risk advice.", "Your treatment for the clot is complete.", "Oxygen level {spo2}%.",
                      "You can stop apixaban. Tell any surgeon about this clot before future operations.", CHEST_WARN),
        }),
    # ------------------------------------------------------------------ paediatrics
    "paeds_asthma": dict(
        label="Childhood asthma", age=(4, 15), pool={"gharbi": 1}, em_pool={"gharbi": 1}, child=True,
        base={"spo2": 0, "sbp": None},
        context=[("CONDITION", "Asthma", "Diagnosed at age 4."), ("ALLERGY", "Cat dander", None),
                 ("QUESTION", "Can she do sport at school?", None)],
        home=["SPO2"],
        first="new", cycle=["review", "wheeze", "review"],
        visits={
            "new": V("new", "CONSULTATION", "child_stable", ["Night cough and wheeze with colds", "Wheezy chest when running at school"],
                     [("J45.0", "Childhood asthma", "CONFIRMED")], ["beclo_child", "child_salb"],
                     "S: {age}{sx}. Recurrent wheeze with viral colds and exercise, night cough. Eczema in infancy, father asthmatic.\n"
                     "O: SpO2 {spo2}%, RR {rr}, HR {hr}, T {temp}. Chest clear today. Growth normal.\n"
                     "A: Asthma, partly controlled.\nP: Low-dose ICS via spacer, reliever via spacer, school action plan. Review 8 weeks.",
                     "Low-dose preventer via spacer; school action plan; review 8 weeks.",
                     "Your child's symptoms fit with asthma.",
                     "Oxygen level {spo2}%, chest clear today.",
                     "Give the preventer inhaler twice daily through the spacer. A copy of the school action plan is attached.",
                     CHILD_WARN, follow_up_weeks=8),
            "review": V("review", "FOLLOW_UP", "child_stable", ["Asthma review", "Childhood asthma follow-up"],
                        [("J45.0", "Childhood asthma, controlled", "CONFIRMED")], [],
                        "S: {age}{sx}. Good control, no night waking, reliever rarely.\nO: SpO2 {spo2}%, RR {rr}, HR {hr}. Spacer technique good.\n"
                        "A: Controlled.\nP: Continue. Review 4 months.", "Continue preventer; review 4 months.",
                        "Your child's asthma is well controlled.", "Oxygen level {spo2}%.", "Carry on with the preventer.", CHILD_WARN, follow_up_weeks=16),
            "wheeze": V("wheeze", "EMERGENCY", "child_wheeze", ["Wheezy and breathless with a cold", "Asthma attack, needing reliever every 2 hours"],
                        [("J45.9", "Acute asthma, moderate", "CONFIRMED")], ["child_pred", "child_salb"],
                        "S: {age}{sx}. 2 days coryza, wheeze increasing, reliever every 2-3 h.\nO: SpO2 {spo2}%, RR {rr}, HR {hr}, T {temp}. "
                        "Moderate recession, widespread wheeze. Salbutamol 10 puffs via spacer x3 + prednisolone. Repeat SpO2 {spo2_end}%, RR settling.\n"
                        "A: Moderate acute asthma.\nP: Prednisolone 3 days, weaning salbutamol plan, review 48 h.",
                        "Prednisolone 3 days; reliever weaning plan; review 48 h.",
                        "Your child had a moderate asthma attack triggered by a cold and responded well to treatment.",
                        "Oxygen level {spo2}% on arrival, {spo2_end}% after treatment.",
                        "Give prednisolone once daily for 3 days and follow the reliever weaning plan.", CHILD_WARN, follow_up_weeks=1, repeat=True),
        }),
    "paeds_acute": dict(
        label="Childhood respiratory infection", age=(0, 6), pool={"gharbi": 1}, em_pool={"gharbi": 1}, child=True,
        base={"spo2": 0, "sbp": None},
        context=[("ALLERGY", "No known allergies", None), ("QUESTION", "When can he go back to nursery?", None)],
        home=["TEMPERATURE"],
        first="acute", cycle=["acute_croup", "check"], max_visits=3,
        visits={
            "acute": V("acute", "EMERGENCY", "child_wheeze", ["Cough, fast breathing and poor feeding", "Wheezy and breathing fast with a cold"],
                       [("J21.9", "Acute bronchiolitis", "CONFIRMED")], ["paracetamol_child"],
                       "S: {age}{sx}. 3 days coryza, cough, feeding reduced to 70% of normal, wet nappies maintained.\n"
                       "O: SpO2 {spo2}%, RR {rr}, HR {hr}, T {temp}. Mild recession, fine crackles and wheeze.\n"
                       "A: Bronchiolitis, mild-moderate, not requiring admission.\nP: Supportive care, small frequent feeds, nasal saline. Review 24-48 h.",
                       "Supportive care; review 24-48 hours.",
                       "Your baby has bronchiolitis, a common chest infection caused by a virus. It usually peaks around day 3-5.",
                       "Oxygen level {spo2}%, breathing rate {rr}, temperature {temp} C.",
                       "Offer small, frequent feeds and use saline drops before feeds.", CHILD_WARN, follow_up_weeks=1, repeat=True),
            "acute_croup": V("acute_croup", "EMERGENCY", "child_stable", ["Barking cough and noisy breathing at night", "Croupy cough and hoarse voice"],
                             [("J05.0", "Croup (acute obstructive laryngitis)", "CONFIRMED")], ["dexa"],
                             "S: {age}{sx}. Barking cough and stridor at night, 1 day coryza.\nO: SpO2 {spo2}%, RR {rr}, HR {hr}, T {temp}. "
                             "Stridor only when upset, no recession at rest (Westley 2).\nA: Mild croup.\nP: Single dose dexamethasone given, observed 1 h, discharged.",
                             "Dexamethasone given; discharged with advice.",
                             "Your child has croup, a viral infection that swells the voice box.",
                             "Oxygen level {spo2}%; noisy breathing only when upset.",
                             "Keep your child calm and upright. Symptoms are often worse at night for 2-3 nights.", CHILD_WARN, repeat=True),
            "check": V("check", "FOLLOW_UP", "child_stable", ["Check-up after chest infection", "Follow-up after bronchiolitis"],
                       [("J21.9", "Acute bronchiolitis, resolved", "CONFIRMED")], [],
                       "S: {age}{sx}. Feeding normally, cough settling.\nO: SpO2 {spo2}%, RR {rr}, HR {hr}, T {temp}. Chest clear.\nA: Resolved.\nP: No follow-up needed.",
                       "No further follow-up.", "Your child has recovered.", "Oxygen level {spo2}%, chest clear.",
                       "No further visits needed.", CHILD_WARN),
        }),
    # ------------------------------------------------------------------ acute cough / bronchitis (primary care)
    "bronchitis": dict(
        label="Acute bronchitis", age=(18, 75), pool={"khelifi": 3, "haddad": 3}, em_pool={},
        base={"spo2": 0, "sbp": (112, 138)},
        context=[("SMOKING", "Never smoked", None), ("ALLERGY", "No known drug allergies", None)],
        home=["TEMPERATURE"],
        first="acute", cycle=["acute"], max_visits=2,
        visits={
            "acute": V("acute", "CONSULTATION", "mild", ["Cough for 10 days after a cold", "Chesty cough and sore throat", "Cough keeping me awake"],
                       [("J20.9", "Acute bronchitis", "CONFIRMED")], ["paracetamol"],
                       "S: {age}{sx}. 10 days cough, initially coryzal, now productive of clear sputum. No breathlessness at rest, no chest pain.\n"
                       "O: T {temp}, SpO2 {spo2}%, RR {rr}, HR {hr}, BP {sbp}/{dbp}. Chest: few scattered wheezes, no focal signs.\n"
                       "A: Acute bronchitis, viral. Antibiotics not indicated.\nP: Symptomatic care, honey, fluids. Expect cough up to 3 weeks.",
                       "Symptomatic care; no antibiotics needed.",
                       "You have acute bronchitis, usually caused by a virus. Antibiotics do not help.",
                       "Temperature {temp} C, oxygen level {spo2}%, no signs of pneumonia.",
                       "Rest, drink plenty, use paracetamol if needed. The cough can last 3 weeks.", INFECT_WARN, repeat=True),
        }),
    # ------------------------------------------------------------------ type 2 diabetes with cardiovascular risk
    "t2d": dict(
        label="Type 2 diabetes", age=(42, 78), pool={"chaabane": 4, "khelifi": 2, "haddad": 1}, em_pool={},
        base={"spo2": 0, "sbp": (134, 154), "diabetic": True},
        context=[("CONDITION", "Type 2 diabetes", None), ("MEDICATION", "Metformin", "1000 mg twice daily."),
                 ("FAMILY_HISTORY", "Mother had diabetes", None), ("CONDITION", "High cholesterol", None)],
        home=["WEIGHT", "HEART_RATE"],
        first="review", cycle=["review", "cv", "review"],
        visits={
            "review": V("review", "FOLLOW_UP", "cardiac", ["Diabetes review", "Diabetes and blood pressure check"],
                        [("E11.9", "Type 2 diabetes mellitus without complications", "CONFIRMED")], ["metformin"],
                        "S: {age}{sx}. Diabetes review. Adherent to metformin, walking 30 min most days.\n"
                        "O: BP {sbp}/{dbp}, HR {hr}, SpO2 {spo2}%, weight stable. HbA1c 7.4%, eGFR 78, urine ACR normal. Feet: normal sensation.\n"
                        "A: T2DM fair control.\nP: Continue metformin. Diet review with dietitian. HbA1c in 3 months.",
                        "Continue metformin; dietitian; HbA1c 3 months.",
                        "Your diabetes control is fair (HbA1c 7.4%).", "Blood pressure {sbp}/{dbp}; HbA1c 7.4%; kidney tests normal.",
                        "Continue metformin and see the dietitian. Repeat blood test in 3 months.", CHEST_WARN, follow_up_weeks=12),
            "cv": V("cv", "FOLLOW_UP", "cardiac", ["Cardiovascular risk review", "Diabetes review with cholesterol results"],
                    [("E11.9", "Type 2 diabetes mellitus without complications", "CONFIRMED"), ("E78.5", "Hyperlipidaemia", "CONFIRMED")],
                    ["atorva20", "dapagliflozin"],
                    "S: {age}{sx}. Occasional atypical chest discomfort after meals.\nO: BP {sbp}/{dbp}, HR {hr}, SpO2 {spo2}%. Total cholesterol {chol} mg/dL, "
                    "fasting glucose 146 mg/dL. ECG: {ecg_txt}.\nA: T2DM with high CV risk.\nP: Add statin and SGLT2 inhibitor. Consider cardiology review if symptoms progress.",
                    "Add statin and SGLT2 inhibitor.",
                    "Because diabetes raises heart risk, we are adding two medicines that protect the heart and kidneys.",
                    "Blood pressure {sbp}/{dbp}; cholesterol {chol} mg/dL.",
                    "Start atorvastatin and dapagliflozin. Drink enough water.", CHEST_WARN, follow_up_weeks=12, cardiac="t2d"),
        }),
    # ------------------------------------------------------------------ chronic cough
    "cough": dict(
        label="Chronic cough", age=(30, 72), pool={"haddad": 2, "khelifi": 2, "park": 2}, em_pool={},
        base={"spo2": 0, "sbp": (114, 136)},
        context=[("CONCERN", "Cough for months", "Worse at night and after meals."), ("SMOKING", "Never smoked", None),
                 ("MEDICATION", "Perindopril", "For blood pressure.")],
        home=[],
        first="assess", cycle=["review"], max_visits=3,
        visits={
            "assess": V("assess", "CONSULTATION", "stable", ["Dry cough for over 2 months", "Persistent cough and throat clearing"],
                        [("R05", "Chronic cough", "WORKING"), ("K21.9", "Gastro-oesophageal reflux disease", "WORKING")], ["omeprazole", "mometasone"],
                        "S: {age}{sx}. 10 weeks dry cough, throat clearing, heartburn after meals, post-nasal drip. Never smoked.\n"
                        "O: SpO2 {spo2}%, RR {rr}, HR {hr}, BP {sbp}/{dbp}. Chest clear. CXR normal. Spirometry normal.\n"
                        "A: Chronic cough, likely upper-airway and reflux contribution.\nP: Trial PPI 8 weeks and nasal steroid. Review.",
                        "Trial of reflux treatment and nasal spray; review 8 weeks.",
                        "Your chest X-ray and breathing test are normal. Reflux and a dripping nose are the most likely causes of the cough.",
                        "Oxygen level {spo2}%, chest X-ray and breathing test normal.",
                        "Take omeprazole before breakfast and use the nasal spray daily for 8 weeks.", RESP_WARN, follow_up_weeks=8),
            "review": V("review", "FOLLOW_UP", "stable", ["Chronic cough review", "Cough follow-up after reflux treatment"],
                        [("R05", "Chronic cough, improving", "CONFIRMED")], [],
                        "S: {age}{sx}. Cough 70% better on PPI and nasal steroid.\nO: SpO2 {spo2}%, HR {hr}, BP {sbp}/{dbp}.\nA: Improving.\nP: Continue 4 more weeks then step down.",
                        "Continue then step down.", "Your cough is much better.", "Oxygen level {spo2}%.",
                        "Continue for 4 more weeks, then reduce the omeprazole.", RESP_WARN, follow_up_weeks=10),
        }),
}

# Population mix for new patients (archetype -> count)
POPULATION = {
    "asthma": 22, "copd": 15, "postcovid": 8, "pneumonia": 10, "htn": 17, "chestpain": 13, "hf": 8, "af": 7,
    "osa": 6, "ild": 4, "bronchiectasis": 4, "pe": 4, "paeds_asthma": 8, "paeds_acute": 6, "bronchitis": 8, "t2d": 7, "cough": 5,
}

APPOINTMENT_REASONS = {
    "asthma": ["Asthma review", "Inhaler check and asthma review", "Asthma follow-up"],
    "copd": ["COPD review", "Breathing review", "COPD follow-up and inhaler check"],
    "postcovid": ["Post-COVID breathlessness review", "Follow-up for breathlessness"],
    "pneumonia": ["Follow-up after chest infection", "Repeat chest X-ray review"],
    "htn": ["Blood pressure review", "Home blood pressure diary review"],
    "chestpain": ["Cardiology follow-up", "Chest pain follow-up"],
    "hf": ["Heart failure review", "Medicine review for heart failure"],
    "af": ["Heart rhythm review", "AF follow-up"],
    "osa": ["CPAP review", "Sleep study results"],
    "ild": ["Lung fibrosis review", "Lung function review"],
    "bronchiectasis": ["Bronchiectasis review"],
    "pe": ["Review on blood thinner"],
    "paeds_asthma": ["Asthma review for my child", "Spacer and inhaler check"],
    "paeds_acute": ["Check-up after chest infection"],
    "bronchitis": ["Persistent cough", "Cough not settling"],
    "t2d": ["Diabetes review", "Blood test results"],
    "cough": ["Cough review"],
}

# Message threads: archetype -> list of (subject, [(role, text), ...]); D = doctor, P = patient.
THREADS = {
    "asthma": [
        ("Reliever use going up", [("P", "Hello doctor, since the weather turned cold I am using the blue inhaler 3 or 4 times a day. Should I do something?"),
                                   ("D", "Thank you for letting me know. Please take the preventer twice a day every day and follow step 2 of your action plan. If you still need the reliever more than 3 times a day after 48 hours, book an appointment this week."),
                                   ("P", "Thank you, it is already better since I am taking the preventer properly."),
                                   ("D", "Good to hear. Keep it up and we will check at your next review.")]),
        ("Inhaler technique question", [("P", "Should I hold my breath after the inhaler? The pharmacist told me something different."),
                                        ("D", "Yes: breathe out fully, seal your lips, breathe in steadily and deeply, then hold your breath for about 10 seconds if you can. Rinse your mouth afterwards. We can check it together at your next visit."),
                                        ("P", "Perfect, thank you.")]),
        ("Exercise and asthma", [("P", "Can I start running again? I get a bit tight in the chest after 10 minutes."),
                                 ("D", "Yes, exercise is good for asthma. Warm up for 10 minutes and take 1 inhalation of your reliever 15 minutes before running. If the tightness continues despite this, we will review your preventer.")]),
    ],
    "copd": [
        ("Sputum colour change", [("P", "My sputum has turned yellow-green since yesterday and I am more breathless. I still have the rescue pack."),
                                  ("D", "This sounds like the start of a flare-up. Please start the rescue pack today (prednisolone and antibiotic) and message or call us if you are not improving in 48 hours, or go to emergency if you are very breathless."),
                                  ("P", "Started this morning. Thank you."),
                                  ("D", "Thank you. I have booked you a review for next week.")]),
        ("Oxygen level on my meter", [("P", "My finger meter shows 91% in the morning. Is that dangerous?"),
                                      ("D", "For you, 90-93% at rest is your usual range, so 91% is acceptable. If it stays below 88% or you feel worse than usual, contact us the same day.")]),
    ],
    "postcovid": [
        ("Return to work", [("P", "Could I have a letter for my employer about a phased return to work?"),
                            ("D", "Of course. I have written a short letter recommending a phased return over 4 weeks. You can download it from your records after your next visit, or I can print it at reception."),
                            ("P", "Thank you very much.")]),
    ],
    "pneumonia": [
        ("Still coughing after antibiotics", [("P", "I finished the antibiotics two days ago. No more fever but I still cough a lot. Is that normal?"),
                                              ("D", "Yes, the cough often lasts 3-6 weeks after pneumonia while the lung heals. As long as the fever has not returned and your breathing is improving, carry on. We will repeat the X-ray at 6 weeks.")]),
    ],
    "htn": [
        ("Home blood pressure readings", [("P", "Here are my readings this week: mornings around 138/86, evenings 132/82. Is it OK?"),
                                          ("D", "Thank you, that is much better than before. The target is below 130/80, so we may adjust slightly at your review. Please keep measuring twice a day for one more week."),
                                          ("P", "Will do.")]),
        ("Ankle swelling", [("P", "Since starting amlodipine my ankles are a bit swollen in the evening."),
                            ("D", "This is a known side effect. It is not dangerous, but we can change the medicine if it bothers you. Let us discuss it at your appointment next week.")]),
    ],
    "chestpain": [
        ("Exercise test preparation", [("P", "Do I need to stop bisoprolol before the exercise test?"),
                                       ("D", "Yes, please do not take bisoprolol for 48 hours before the test unless you have chest pain. Wear comfortable shoes and have a light breakfast."),
                                       ("P", "Understood, thank you.")]),
        ("Chest pain question", [("P", "I had a short chest tightness climbing the stairs yesterday, it went away after 2 minutes."),
                                 ("D", "Thank you for telling me. Use your GTN spray if it happens again. If pain lasts more than 10 minutes or happens at rest, call emergency services. I have moved your review earlier.")]),
    ],
    "hf": [
        ("Weight going up", [("P", "My weight went from 78 to 80 kg in three days and my ankles are swollen."),
                             ("D", "Please take an extra furosemide 40 mg tablet for the next 3 days and continue weighing every morning. If you become more breathless or weight keeps rising, come in today."),
                             ("P", "Weight is down to 78.5 this morning."),
                             ("D", "Excellent, go back to your usual dose from tomorrow.")]),
    ],
    "af": [
        ("Dental extraction and apixaban", [("P", "I need a tooth removed next week. Do I stop apixaban?"),
                                            ("D", "For a simple extraction, skip the morning dose on the day of the procedure and restart in the evening if there is no bleeding. Please tell the dentist you take apixaban.")]),
    ],
    "osa": [
        ("CPAP mask leaking", [("P", "The CPAP mask leaks and wakes me up. Can I try another size?"),
                               ("D", "Yes, I have asked the technician to call you to try a medium nasal-pillow mask this week.")]),
    ],
    "t2d": [
        ("Blood test results", [("P", "Have my blood test results come back?"),
                                ("D", "Yes. Your HbA1c is 7.1%, slightly better than last time, and your kidney function is normal. We will go through it at your review.")]),
    ],
    "paeds_asthma": [
        ("School action plan", [("P", "Could you send a copy of the asthma action plan for the school nurse?"),
                                ("D", "Of course, it is attached to the last visit summary in your records. You can download and print it from there.")]),
    ],
    "bronchiectasis": [
        ("Sputum sample", [("P", "Where do I drop off the sputum sample?"),
                           ("D", "At the clinic laboratory on the ground floor, before 11am, Monday to Friday.")]),
    ],
}

GENERIC_THREADS = [
    ("Sick note", [("P", "Could I have a sick note for the days I was off work last week?"),
                   ("D", "Yes, I have prepared it. You can collect it at reception or download it from your records.")]),
    ("Appointment time", [("P", "Is it possible to come 30 minutes later on the day of my appointment?"),
                          ("D", "Please choose another free time in the booking page and cancel the current one; I will confirm it.")]),
]

REFILL_NOTES = ["Running low, about one week left.", "Last inhaler, please renew.", "Pharmacy needs a new prescription.",
                None, None, "Travelling next month, would like an extra box.", "Almost finished."]
REFILL_DENY_NOTES = ["Due for review first: please book an appointment this month.",
                     "This medicine was stopped at your last visit. Let us discuss at your review.",
                     "Please use the maintenance inhaler instead; the old one was replaced."]
REFILL_APPROVE_NOTES = ["Renewed for 3 months.", "Approved. Collect from your usual pharmacy.", None, "Renewed. Review due in 2 months."]

MAYA_PLAN = True
