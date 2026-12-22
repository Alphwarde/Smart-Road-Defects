# Smart Road Defects Detection System 🚦🚗

[![Project Status](https://img.shields.io/badge/Status-Concept%20Phase-blue)](https://www.repostatus.org/#concept)  [![License](https://img.shields.io/badge/License-AGPL--3.0-blue)](LICENSE)

**Making Roads Safer and Smarter for Everyone.**

## Introduction

Road defects are a pervasive problem worldwide, leading to vehicle damage, accidents, and increased travel times. The **Smart Road Defects Detection System** is an innovative project designed to address this issue by leveraging the power of AI and mobile technology. Our system provides a comprehensive, free-of-cost solution for both drivers and governments to identify, track, and ultimately mitigate road defects.

This project utilizes a smartphone application with integrated AI object detection to automatically identify road defects like potholes, cracks, and rutting.  By combining visual data with GPS location and sensor data from the phone, we create a rich database of road conditions. This data is then used to:

* **Warn drivers in real-time** about upcoming road hazards, promoting safer journeys.
* **Provide governments with a continuously updated, detailed map of road defects**, enabling efficient maintenance prioritization and resource allocation.
* **Build a massive, high-quality dataset** for future research and development in transportation infrastructure and machine learning.

Our mission is to enhance road safety globally and contribute positively to society by making this technology freely accessible to all drivers and governments.

## Key Features

* **AI-Powered Road Defect Detection:**  Utilizes a trained YOLO object detection model for accurate and automatic identification of various road defects from smartphone camera footage.
* **Real-time GPS Location Tagging:** Automatically records the precise GPS coordinates (Longitude and Latitude) of each detected defect.
* **Severity Measurement:** Employs accelerometer and gyroscope data to estimate the severity of a defect based on vehicle impact, providing a more nuanced understanding of road conditions.
* **Driver Warning System:** Offers customizable visual and auditory warnings to drivers about approaching defects, integrated seamlessly with existing navigation apps.
* **Comprehensive Web Platform:** Features an interactive map displaying all collected defect data, allowing drivers to plan safer routes and governments to visualize road conditions effectively.
* **Large-Scale Data Collection:** Designed for continuous and widespread data collection, building a valuable and ever-growing database of road defects.
* **User-Friendly Mobile App:** Developed with Kotlin for a smooth and intuitive user experience, allowing for both passive data collection and active warning system usage.
* **Robust Python Server:**  Handles data communication, storage, and facilitates access for government authorities, ensuring data security and reliability.
* **Free of Cost for Drivers and Governments:**  Committed to providing this technology as a public good, ensuring accessibility for everyone.

## How It Works (Methodology)

The Smart Road Defects Detection System operates through a user-friendly mobile application and a backend server infrastructure. Here's a breakdown of the workflow:

**For Drivers:**

1. **Setup:** Drivers mount their smartphones in their vehicle, ensuring a clear view of the road ahead.
2. **Choose a Mode:**
    * **Warning System Mode:** The app uses data from our database to warn the driver of upcoming defects within a safe distance. Warnings are customizable (visual or auditory) and designed for seamless integration with navigation apps like Google Maps.
    * **Data Collection Mode:**  The app utilizes the phone's camera and AI model to continuously scan the road for defects while the driver is driving. This data is collected passively in the background, allowing the driver to use their phone normally.
3. **Automatic Data Collection:** In data collection mode, when the AI model detects a defect:
    * An image of the defect is captured using the phone's camera.
    * The GPS location (latitude and longitude) is recorded.
    * Accelerometer and gyroscope data is collected briefly to assess potential impact severity.
4. **Data Transmission:**  The collected data is securely transmitted to our Python server for storage and processing.
5. **Benefit from Warnings:** Drivers using the warning system mode receive real-time alerts about defects based on the continuously updated database.

**For Governments and Data Access:**

1. **Data Aggregation and Storage:** The Python server aggregates data from all users, organizing it into a structured database. Each defect is assigned a unique folder containing its image, GPS location, severity data, and other relevant information.
2. **Web Platform Access:** Government authorities can access the data through a dedicated website.
3. **Data Visualization and Analysis:** The website features an interactive map that visually represents the distribution and severity of road defects across the road network. This allows governments to:
    * Identify high-priority areas for maintenance.
    * Track trends in road deterioration.
    * Make data-driven decisions for infrastructure management.

## Benefits

**For Drivers:**

* **Enhanced Safety:** Real-time warnings help drivers avoid sudden maneuvers and potential accidents caused by road defects.
* **Improved Trip Planning:** The website map allows drivers to visualize road conditions and plan safer, more efficient routes.
* **Reduced Vehicle Wear and Tear:** By avoiding severe road defects, drivers can minimize damage to their vehicles and reduce maintenance costs.
* **Free and Accessible:**  The system is completely free for drivers, making road safety technology accessible to everyone.

**For Governments:**

* **Comprehensive and Up-to-Date Road Defect Database:** Provides a continuously updated, detailed view of road conditions across their jurisdiction.
* **Data-Driven Maintenance Prioritization:** Enables governments to allocate resources efficiently by prioritizing roads with the most severe and frequent defects.
* **Trend Analysis and Proactive Maintenance:** Facilitates the identification of patterns and trends in road deterioration, allowing for proactive maintenance strategies and cost savings.
* **Free and Practical Solution:** Offers a cost-effective and practical solution for road infrastructure management without requiring expensive dedicated equipment.

**Data & Future Research:**

* **Massive High-Quality Dataset:** The project generates an incredibly valuable dataset of road defect data, which can be used for further research and development in machine learning, computer vision, and transportation engineering globally.
* **Foundation for Innovation:** This dataset can fuel future innovations in autonomous driving, smart city initiatives, and advanced road maintenance technologies.

## Technologies Used

* **Mobile App (Android):**
    * **Kotlin:** Native Android development language for a performant and user-friendly app.
    * **Camera API:** For capturing road defect images.
    * **GPS API:** For location tracking.
    * **Accelerometer and Gyroscope:** For severity measurement.
    * **YOLO Object Detection Model (Trained on Python):** Integrated for real-time defect detection.
    * **MapLibre and OpenStreetMap:** For the map, routes and road health.

* **Server:**
    * **Python (Flask/Django):** Backend server for data communication, storage, and API development.
    * **Database (e.g., PostgreSQL, MySQL):** For storing and managing the large dataset of road defects.

* **Website (Frontend):**
    * **HTML, CSS, JavaScript:** For building the user interface.
    * **JavaScript Mapping Library (e.g., Leaflet, Google Maps JavaScript API):** For interactive map visualization of defect data.

* **AI/ML:**
    * **YOLO (You Only Look Once):**  Architecture used for training the object detection model.
    * **Python (TensorFlow/PyTorch):** Used for model training and dataset curation.

## Running the Project

**Server** (Python 3.10+) listens on port 8000. It keeps its SQLite database and photos in `Server/data`, or in `POTHOLE_DATA_DIR` if you set it:

```
pip install -r Server/requirements.txt
python Server/server2.py
```

Accounts are confirmed with a code sent by email. Set these environment variables to send real emails; without `SMTP_HOST`, the code is printed in the server's window instead, which is only meant for development:

| Variable | Example |
| --- | --- |
| `SMTP_HOST` | `smtp.example.com` |
| `SMTP_PORT` | `587` (the default; must support STARTTLS) |
| `SMTP_USER`, `SMTP_PASSWORD` | the mailbox's sign-in |
| `MAIL_FROM` | `no-reply@example.com` (defaults to `SMTP_USER`) |

Detections saved by the earlier, text-file version can be copied into the database with `python Server/import_logs.py`.

Photos are cleaned before they are saved: people and vehicles are blurred, and the phone's details and location are removed from the file. This uses `Server/people_and_vehicles.onnx`, Ultralytics' YOLO26n trained on COCO (AGPL-3.0). It misses some, so treat the photos as private.

The server also checks every report with two heavier models, described under [Checking Reports](#checking-reports). With the blurring, the server used about 600 MB of memory.

Passwords and locations are sent to the server, so put it behind HTTPS before anyone outside your own network uses it.

**Website** listens on port 5000. Set `FLASK_DEBUG=1` to debug it, on your own machine only:

```
pip install -r Website/requirements.txt
python Website/website.py
```

**Android app:** open `App/android_app` in Android Studio, copy the lines from `local.properties.example` into `local.properties`, and fill in the server address and the email address for questions about privacy. When your network changes, this is the only file to update.

The app follows the Figma design, in English and Arabic. Its main parts:

| Page | What it does |
| --- | --- |
| First launch | The terms and the privacy notice. Nothing is sent before the user agrees. Raise `VERSION` in `ConsentActivity.kt` to ask everyone again |
| Home | Totals, the car in use, and **Connect**, which starts the camera |
| Connected | Finds potholes and reports them while the car is moving, and warns about 10 seconds before one that was reported. At low speed that is at least 100, 50 or 30 metres before a dangerous, moderate or minor one, and never more than 350. Leaving the app keeps it running in a small window (Android 8 and newer) |
| Vehicles | The list of cars. Makes and models come from `assets/cars.txt` |
| Map | Road health, each confirmed pothole when zoomed in, and routes between two places |
| Settings | Personal information, language, FAQs, terms of use, privacy notice, a link to this source code, and signing out |

"Potholes avoided" counts potholes the driver was warned about and then passed. "Estimated Money Saved" multiplies that by an assumed 0.75 JD, which is `DINARS_PER_POTHOLE` in `Profiles.kt`.

**Tests:** run `python -m unittest` inside `Server`, and `gradlew testDebugUnitTest` inside `App/android_app`.

## Checking Reports

The phone's small model finds potholes, and the server checks each one before drivers see it. The app sends the camera frame and the spot in it. Two models judge them on the server's processor, without a graphics card:

- `Server/pothole_detector.onnx`: YOLO26s, trained on the same photos as the phone's model. It searches the whole photo again (AGPL-3.0).
- `Server/pothole_closeup.onnx`: Meta's DINOv2 ViT-B/14, trained on close-ups of potholes and of the phone model's mistakes in those photos.

Their opinions and the phone's confidence give the chance that the report is real:

| Chance | What happens |
| --- | --- |
| 88% or more | Confirmed at once |
| 60% to 88% | Waits until another drive reports the same place, also at 60% or more |
| 30% to 60% | Waits for a reviewer |
| Under 30% | Rejected |

On 799 reports from test photos, 79% were real. Of those confirmed at once 95% were, and they held 69% of the real ones. This has not been measured on Jordanian roads. The limits are at the top of `Server/detections.py`. If a check fails, the report waits for a reviewer.

## Reviewing Reports

The page is for marking repairs and correcting mistakes. Nobody has to approve reports. Reviewers sign in with their app account at `/admin/` on the server, on a computer or a phone:

| Status | Meaning |
| --- | --- |
| Waiting | The automatic check wasn't certain. Several reports within 15 metres are shown as one |
| Confirmed | A real pothole: on the map, in warnings and in road health |
| Fixed | Repaired, with a photo of the repair if one was added. No longer shown to drivers. If it is reported again, it is checked like a new one |
| Not potholes | Never shown to drivers |

The first admin signs up in the app and is then chosen on the server with `python Server/set_role.py someone@example.com admin`. After that, admins add and remove reviewers on the page's Team tab.

Databases from before reviewing existed are upgraded when the server starts. Their reports start as "Waiting", because the automatic check needs the spot that newer versions of the app send.

## Navigation and Road Health

The **Map** tab shows streets coloured by how many separate potholes were confirmed per kilometre:

| Colour | Potholes per km | |
| --- | --- | --- |
| Blue | under 3 | few, or none reported |
| Yellow | 3 to 7 | some |
| Red | 7 or more | many |

Reports within 15 metres of each other count as one pothole, and density is measured over about 500 metres. Streets nobody has reported on have no colour. On a route they are blue, which means "no reports", not "checked and smooth".

For a destination, the app compares up to three routes and suggests the one with the fewest potholes, as long as it takes at most 25% plus 3 minutes longer than the fastest. The limits are at the top of `Server/roads.py`.

The map needs no key. It uses free services built on OpenStreetMap: OpenFreeMap for the map, and, through our server, Valhalla for routes and Photon for search. They receive the places and routes people ask for, but not who asked. The public servers only allow light use, so host your own before releasing the app and set `ROUTER_URL` and `PLACES_URL` on the server.

## The Pothole Model

The app runs `potholes_yolo26n.tflite`, a YOLO26n model trained on 5,492 road photos (2,197 of them with potholes) from Japan, India, the Czech Republic and the United States. On 1,278 photos kept out of training, half of them with potholes:

| | Previous model (confidence 0.30) | This model (confidence 0.25) |
| --- | --- | --- |
| AP50 | 0.077 | 0.507 |
| Potholes found | 17% | 44% |
| Reports that are right | 22% | 63% |
| False alarms on photos without potholes | 24% | 5% |

It has not been measured on Jordanian roads.

To train it again, download the country zips of [RDD2022](https://doi.org/10.6084/m9.figshare.21431547) and, inside `Tools/model`:

```
pip install -r requirements.txt ultralytics==8.4.250
python prepare.py folder Japan.zip India.zip Czech.zip United_States.zip
python train.py folder/data.yaml results
yolo export model=results/yolo26n-640/weights/best.pt format=litert end2end=False
python evaluate.py best.tflite Japan.zip India.zip Czech.zip United_States.zip
```

Training needs an NVIDIA GPU with a CUDA build of PyTorch, and the export step only works on Linux or macOS (WSL is fine). `potholes_yolo26n.pt` holds the trained weights, to export again or train further.

The photos are from RDD2022 (Arya et al.), licensed CC BY-SA 4.0. The model is made with Ultralytics YOLO, licensed AGPL-3.0.

## Getting Started (Conceptual - Future Development)

While this project is currently in a conceptual/development phase, here's a glimpse of how users might interact with it in the future:

**For Drivers:**

1. **Download the App:**  Download the "Smart Road Defects Detection System" app from the [Google Play Store Link - *Coming Soon*].
2. **Install and Grant Permissions:** Install the app and grant necessary permissions (camera, GPS, sensor access).
3. **Connect and Start Driving:** Mount your phone in your car and press **Connect** on the Home page.
4. **Benefit from Safer Drives!**

**For Governments:**

1. **Website Access:**  Request access to the government portal at [Website Link - *Coming Soon*].
2. **Login and Explore:** Log in with your provided credentials and explore the interactive map and data dashboards.
3. **Utilize Data for Road Maintenance Planning.**

**For Developers (Contributing - Future Possibilities):**

We welcome contributions to this project in the future!  If you are interested in contributing, please check out our [Contributing Guidelines - *Coming Soon*] and stay tuned for updates on how to get involved.

## Future Plans

* **Car Integration:**  Integrate the system directly into vehicle systems, utilizing built-in cameras and processing power for seamless and more robust defect detection.
* **Expanded Data Collection:**  Collect additional data points such as road surface type, traffic volume, weather conditions, and construction materials to create even richer insights.
* **Advanced Deep Learning Models:**  Train more sophisticated deep learning models to predict road defect formation and degradation based on various factors.
* **Global Dataset and Expansion:**  Expand data collection efforts globally to create a truly comprehensive and worldwide dataset of road quality measures.
* **Integration with Navigation Apps:**  Work towards direct integration with popular navigation apps like Google Maps to provide seamless real-time warnings to a wider user base.

## Development History

- **2024:** the project was created for a competition.
- **Early 2025:** the code was uploaded to GitHub, and development then stopped.
- **Mid 2026:** development started again.

The project is deposited at the Department of the National Library in Jordan (دائرة المكتبة الوطنية الأردنية).

## License

This project is licensed under the [GNU Affero General Public License, version 3](LICENSE) (AGPL-3.0). If you share the app or a changed version of it, or run a changed server that other people use, you must offer them its source code under the same license.

Some parts come from others and keep their own terms:

- **Original project:** this is a modified version of [Smart Pothole Detection System](https://github.com/Team-POFR/Smart-Pothole-Detection-System) by Team-POFR, released under the [Apache License 2.0](LICENSES/Apache-2.0.txt).
- **YOLO models:** made with [Ultralytics YOLO](https://www.ultralytics.com/license), AGPL-3.0.
- **Training photos:** RDD2022 (Arya et al.), CC BY-SA 4.0. The photos are not in this repository.
- **Website:** Bootstrap and jQuery, MIT.

## Contact & Support

For any questions, feedback, or inquiries, please contact us at: Hashemax16@gmail.com 

---

**Let's make roads safer, together!** 🚀
