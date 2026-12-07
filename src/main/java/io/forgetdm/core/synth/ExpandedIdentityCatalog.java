package io.forgetdm.core.synth;

import java.util.LinkedHashSet;
import java.util.List;

/** Version 2 fictional combinations. Ordering is a masking compatibility contract: never edit in place. */
public final class ExpandedIdentityCatalog {
    private ExpandedIdentityCatalog() {}
    private static final List<String> GIVEN = List.of(("Aadhya Aaradhya Aarna Aaryan Aayush Abhay Abhinav Adarsh Aditya Advait Advika Akhil Akshara "
            + "Ameya Amrita Anagha Anand Ananya Anika Anirudh Anjali Ansh Anshika Anvi Aparna Arjun Arnav Arpita Arya Ashish Ashwini "
            + "Atharv Avani Avinash Bhavya Bhuvan Chaitanya Charu Darshan Deepa Deepak Dev Devika Dhruv Diya Divya Esha Gauri "
            + "Gayatri Girish Harini Harish Harsh Hemant Hema Ishan Ishita Jatin Jaya Jeevan Jyoti Kabir Kalyani Karan Kavya "
            + "Keshav Kirti Krishna Lakshmi Lalit Lavanya Madhav Madhavi Mahesh Manav Manisha Meera Mihir Mohan Naman Nandini "
            + "Navya Neel Neha Nikhil Nilesh Nisha Nitin Om Pallavi Parth Pooja Pranav Pratik Preeti Priya Rahul Rajat Rajesh "
            + "Rakesh Rashi Ravi Reema Rishi Rohan Rohit Roshni Saanvi Sakshi Sameer Sanjay Sarika Satish Shalini Shreya "
            + "Shruti Siddharth Sneha Soham Sonal Suresh Swati Tanvi Tarun Tejas Trisha Uday Uma Vaibhav Varun Ved Vibha "
            + "Vidya Vijay Vikram Vinay Vivek Yash Yashika").split(" "));
    private static final List<String> FAMILY = List.of(("Acharya Agarwal Agrawal Anand Arora Awasthi Babu Bajaj Balakrishnan Bandyopadhyay Banerjee "
            + "Bansal Basu Batra Bedi Behera Bhardwaj Bhat Bhatia Bhattacharya Biswas Bora Bose Chakraborty Chandra Chatterjee "
            + "Chauhan Chawla Choudhury Chopra Dalal Das Datta Desai Deshmukh Deshpande Dewan Dey Dhawan Dubey Dutta Ghosh "
            + "Goel Gogoi Gokhale Goswami Gupta Hegde Iyer Jain Jha Joshi Kadam Kapoor Karmakar Kaul Kaur Khanna Kohli "
            + "Krishnan Kulkarni Kumar Lal Mahajan Majumdar Malhotra Malik Mehta Menon Mishra Mitra Mukherjee Nair Nambiar "
            + "Naik Narayan Nayak Nigam Pal Pandey Pant Parekh Patil Patel Pillai Prasad Puri Raghavan Rai Rajan Rao Rathore "
            + "Rawat Ray Reddy Roy Saha Sahoo Saini Sanyal Sarkar Saxena Sen Sethi Shah Sharma Shetty Shukla Singh Sinha "
            + "Srinivasan Subramanian Suri Swain Talwar Tandon Thakur Thomas Tiwari Trivedi Varma Verma Yadav").split(" "));
    private static final class Names {
        static final List<String> FIRST = expand(SyntheticNameCatalog.firstNames("IN", "ANY"), GIVEN, " ", 16000);
        static final List<String> LAST = expand(SyntheticNameCatalog.lastNames("IN"), FAMILY, "-", 24000);
    }
    public static List<String> indianFirstNames() { return Names.FIRST; }
    public static List<String> indianLastNames() { return Names.LAST; }
    private static List<String> expand(List<String> legacy, List<String> roots, String separator, int limit) {
        var result = new LinkedHashSet<String>(legacy);
        result.addAll(roots);
        for (String a : roots) for (String b : roots) {
            if (!a.equals(b)) result.add(a + separator + b);
            if (result.size() >= limit) return List.copyOf(result);
        }
        return List.copyOf(result);
    }
    private static final class Companies { static final List<String> VALUES = companies(); }
    public static List<String> companyNames() { return Companies.VALUES; }
    private static List<String> companies() {
        String[] prefixes = "Amber Azure Blue Cedar Clear Coral Crimson Crystal Dawn Delta Emerald Evergreen Golden Grand Green Indigo Ivory Jade Lunar Maple Meadow Meridian Nimbus North Nova Oak Ocean Olive Opal Orchid Pacific Pearl Pine Polar Prime Quartz River Ruby Sapphire Silver Solar South Spring Summit Sunrise Teal Terra Violet West Willow".split(" ");
        String[] roots = "Anchor Beacon Birch Bridge Brook Canyon Cascade Cloud Coast Crest Dune Eagle Falcon Fern Field Finch Forest Garden Grove Harbor Haven Hawk Hill Horizon Island Lake Leaf Lotus Marsh Mountain Oasis Orchard Peak Prairie Ridge Rock Shore Sky Spark Stone Stream Swan Tide Trail Valley Vista Wave Willow Wing Wood".split(" ");
        String[] sectors = {"Analytics", "Consulting", "Digital", "Engineering", "Foods", "Logistics", "Manufacturing", "Materials", "Research", "Services", "Systems", "Technologies"};
        var names = new LinkedHashSet<String>();
        for (String p : prefixes) for (String r : roots) for (String s : sectors) names.add(p + " " + r + " " + s);
        return List.copyOf(names);
    }
}
