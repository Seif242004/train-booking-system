# fares

## times
Source: docs/ARCHITECTURE.md, flow 2; CLAUDE.md, fares
Keywords: departure,arrival,timetable
English question: Where are the boarding and arrival times?
English answer: The search results and seat map show the times for your selected journey.
Arabic question: أين أجد وقت الركوب والوصول؟
Arabic answer: تعرض نتائج البحث وخريطة المقاعد أوقات المسار الذي اخترته.

## currency
Source: docs/ARCHITECTURE.md, flow 2; CLAUDE.md, fares
Keywords: currency,egp
English question: What currency are fares in?
English answer: Fares are shown in Egyptian pounds (EGP).
Arabic question: ما عملة الأسعار؟
Arabic answer: تُعرض الأسعار بالجنيه المصري.

## segments-fare
Source: docs/ARCHITECTURE.md, flow 2; CLAUDE.md, fares
Keywords: fare,segment
English question: How is the journey fare calculated?
English answer: The system sums the fares for the segments you travel in the selected class.
Arabic question: كيف يُحسب سعر الرحلة؟
Arabic answer: يجمع النظام أسعار المقاطع التي تسافر فيها حسب الدرجة المختارة.

## class-fare
Source: docs/ARCHITECTURE.md, flow 2; CLAUDE.md, fares
Keywords: class,fare
English question: Does the class affect the fare?
English answer: Each segment has a fare for each coach class. Check your journey for the current fare.
Arabic question: هل يؤثر اختيار الدرجة على السعر؟
Arabic answer: لكل مقطع سعر بحسب درجة العربة. راجع تفاصيل رحلتك لمعرفة السعر الحالي.

## standing-fare
Source: docs/ARCHITECTURE.md, flow 2; CLAUDE.md, fares
Keywords: standing,fare
English question: What does standing cost?
English answer: A standing place costs the fare of its coach class for your journey.
Arabic question: ما سعر مكان الوقوف؟
Arabic answer: يُحسب سعر مكان الوقوف وفق درجة العربة والمسار الذي اخترته.

## segment-seat
Source: docs/ARCHITECTURE.md, flow 2; CLAUDE.md, fares
Keywords: seat,segment,available
English question: When is a seat available?
English answer: A seat must be free on every segment between your boarding and destination stops.
Arabic question: متى يكون المقعد متاحًا؟
Arabic answer: يجب أن يكون المقعد متاحًا في كل مقطع بين محطة الركوب ومحطة الوصول.

## standing-capacity
Source: docs/ARCHITECTURE.md, flow 2; CLAUDE.md, fares
Keywords: standing,capacity,segment
English question: How are standing places counted?
English answer: For each coach the limit is the smallest number of places left on any segment of your journey.
Arabic question: كيف يُحسب عدد أماكن الوقوف؟
Arabic answer: العدد المتاح في كل عربة هو أقل عدد من الأماكن المتبقية عبر مقاطع رحلتك.

## held
Source: docs/ARCHITECTURE.md, flow 2; CLAUDE.md, fares
Keywords: held,seat
English question: What does held mean?
English answer: A place is temporarily reserved and is unavailable for an overlapping journey.
Arabic question: ماذا يعني أن المكان محجوز مؤقتًا؟
Arabic answer: المكان مخصص مؤقتًا ولا يتاح لمسار يتداخل معه.
